{-# LANGUAGE OverloadedStrings #-}
{-# LANGUAGE ScopedTypeVariables #-}

module Main (main) where

import Control.Concurrent
import Control.Exception
import Control.Monad
import Data.Aeson
import qualified Data.ByteString.Lazy.Char8 as BL
import Data.Char (isDigit)
import Data.List (isPrefixOf)
import Data.Maybe (fromMaybe, isJust)
import Data.String (fromString)
import qualified Data.Text as T
import qualified Data.Text.IO as TIO
import Data.Time
import qualified Network.Socket as S
import Network.Wai.Handler.Warp
import Network.Wai.Handler.WarpTLS (runTLS)
import GHC.IO.Encoding (setLocaleEncoding)
import System.Exit
import System.FilePath
import System.IO
import System.Posix.Files (setFileCreationMask)
import System.Process
import System.Environment (getArgs)
import System.Timeout (timeout)
import Text.Read (readMaybe)

import Lantern.Devices
import Lantern.Identity
import Lantern.Pairing
import Lantern.Server
import Lantern.Speech
import Lantern.Store
import Lantern.Upstream

usage :: String
usage = unlines
  [ "lantern-gateway serve [--listen ADDRESS] [--port 8443] [--upstream-port 8080]"
  , "lantern-gateway pair [--text]     show a QR code to pair a phone (and its text)"
  , "lantern-gateway devices           list paired phones"
  , "lantern-gateway revoke NAME|ID    unpair a phone"
  ]

main :: IO ()
main = do
  setLocaleEncoding utf8  -- phone names may not be ASCII, whatever the locale
  hSetBuffering stdout LineBuffering
  _ <- setFileCreationMask 0o077
  dir <- configDir
  ensureDir dir
  getArgs >>= \case
    "serve" : options | Just set <- flags options -> serve dir set
    ["pair"] -> pairPhone dir False
    ["pair", "--text"] -> pairPhone dir True
    ["devices"] -> showDevices dir
    ["revoke", who] -> revokeDevice dir (T.pack who)
    _ -> hPutStr stderr usage >> exitFailure
  where
    flags (k : v : rest) | k `elem` ["--listen", "--port", "--upstream-port"] = ((k, v) :) <$> flags rest
    flags [] = Just []
    flags _ = Nothing

-- | Where the running gateway can be reached, noted for @pair@.
data Serving = Serving { host :: String, servingPort :: Int }

instance ToJSON Serving where
  toJSON s = object ["host" .= host s, "port" .= servingPort s]

instance FromJSON Serving where
  parseJSON = withObject "serving" $ \o -> Serving <$> o .: "host" <*> o .: "port"

serve :: FilePath -> [(String, String)] -> IO ()
serve dir options = do
  listen <- case lookup "--listen" options of
    Just a -> pure a
    Nothing -> lanAddress >>= maybe (die noAddress) pure
  port <- number "--port" 8443
  upstreamPort <- number "--upstream-port" 8080
  identity' <- ensureIdentity dir
  _ <- listDevices dir  -- say now if the list of phones can't be read
  env <- Env dir identity' <$> newUpstream upstreamPort <*> newMVar ()
    <*> (speechDir >>= newSpeech)
  let settings = setHost (fromString listen) . setPort port . setServerName ""
        . setHTTP2Disabled . setOnException quiet
        . setBeforeMainLoop (announce listen port identity') $ defaultSettings
  runTLS (tlsFor env) settings (application env)
  where
    number name standard = case lookup name options of
      Nothing -> pure standard
      Just v -> maybe (die (name <> " needs a number")) pure (readMaybe v)
    noAddress = "Couldn't find this computer's address on your network. Give it with --listen."
    announce listen port identity' = do
      writeJson (dir </> "serving.json") (Serving listen port)
      let Fingerprint f = ownFingerprint identity'
      putStrLn ("Listening on " <> listen <> ":" <> show port)
      TIO.putStrLn ("Certificate fingerprint: " <> f)
    -- strangers failing the handshake and phones hanging up are not news,
    -- but something going wrong while answering a phone is
    quiet request problem =
      when (isJust request && defaultShouldDisplayException problem) $ hPrint stderr problem

-- | This computer's first private IPv4 address on a real network card.
lanAddress :: IO (Maybe String)
lanAddress = handle (\(_ :: IOException) -> pure Nothing) $ do
  out <- readProcess "ip" ["-4", "-o", "addr", "show", "scope", "global"] ""
  pure $ case [ address | _ : card : "inet" : cidr : _ <- map words (lines out)
              , not (any (`isPrefixOf` card) ["docker", "br-", "veth", "virbr", "tun", "wg", "tailscale"])
              , let address = takeWhile (\c -> isDigit c || c == '.') cidr
              , private address ] of
    a : _ -> Just a
    [] -> Nothing
  where
    private a = "192.168." `isPrefixOf` a || "10." `isPrefixOf` a
      || any (\n -> ("172." <> show n <> ".") `isPrefixOf` a) [16 .. 31 :: Int]

pairPhone :: FilePath -> Bool -> IO ()
pairPhone dir showText = do
  identity' <- ensureIdentity dir
  serving <- readJson (dir </> "serving.json")
  up <- maybe (pure False) reachable serving
  Serving listening port <- case serving of
    Just s | up -> pure s
    _ -> die "The gateway isn't running. Start it first: systemctl --user start lantern-gateway"
  -- listening everywhere still means the phone needs one address to go to
  address <- if listening /= "0.0.0.0" then pure listening
             else lanAddress >>= maybe (die "Couldn't find this computer's address.") pure
  -- the offer must not outlive this command
  flip finally (closeOffer dir) $ do
    token <- newOffer dir lifetime
    let Fingerprint f = ownFingerprint identity'
        text = BL.unpack (encode (object
          [ "v" .= (1 :: Int), "hosts" .= [address], "port" .= port
          , "fingerprint" .= f, "token" .= token ]))
    drawn <- drawQr text
    unless drawn $ putStrLn "Couldn't draw the QR code. Is qrencode installed?"
    when (showText || not drawn) $ putStrLn ("The pairing text:\n" <> text)
    putStrLn ("Scan this with Lantern within " <> show (round lifetime `div` 60 :: Int) <> " minutes.")
    getCurrentTime >>= waitFor . addUTCTime lifetime
  where
    -- qrencode writes to the terminal itself; its blocks never pass through here
    drawQr text = handle (\(_ :: IOException) -> pure False) $ do
      hFlush stdout
      let qrencode = (proc "qrencode" ["-t", "ANSIUTF8", "-m", "2"]) { std_in = CreatePipe }
      withCreateProcess qrencode $ \input _ _ process -> do
        forM_ input $ \h -> hPutStr h text >> hClose h
        (== ExitSuccess) <$> waitForProcess process
    reachable (Serving address port) = handle (\(_ :: IOException) -> pure False) $ do
      let hints = S.defaultHints { S.addrSocketType = S.Stream }
          target = if address == "0.0.0.0" then "127.0.0.1" else address
      info : _ <- S.getAddrInfo (Just hints) (Just target) (Just (show port))
      fmap (fromMaybe False) . timeout 2000000 $
        bracket (S.openSocket info) S.close $ \sock -> True <$ S.connect sock (S.addrAddress info)
    waitFor until' = do
      now <- getCurrentTime
      offer <- currentOffer dir
      case offer >>= claim of
        Just c | now < until' -> confirm c
        _ | now >= until' -> putStrLn "The code has expired. Run pair again for a new one."
        _ -> threadDelay 500000 >> waitFor until'
    confirm (Claim name print') = do
      TIO.putStrLn ("\nA phone calling itself \"" <> name <> "\" wants to pair.")
      TIO.putStrLn ("Its code is " <> shortCode print' <> ". Check that your phone shows the same.")
      putStr "Pair it? [y/N] "
      hFlush stdout
      answer <- getLine
      if answer `elem` ["y", "Y", "yes"]
        then addDevice dir name print' >> putStrLn "Paired."
        else putStrLn "Refused."

showDevices :: FilePath -> IO ()
showDevices dir = do
  devices <- listDevices dir
  when (null devices) $ putStrLn "No phones are paired."
  forM_ devices $ \d -> TIO.putStrLn $ T.intercalate "  "
    [ shortCode (deviceFingerprint d)
    , T.pack (formatTime defaultTimeLocale "%Y-%m-%d" (pairedAt d))
    , deviceName d ]

revokeDevice :: FilePath -> T.Text -> IO ()
revokeDevice dir who = revoke dir who >>= \case
  Right d -> TIO.putStrLn ("Revoked " <> deviceName d <> ".")
  Left [] -> die "No paired phone matches. See: lantern-gateway devices"
  Left _ -> die "More than one phone matches. Use the code shown by: lantern-gateway devices"
