{-# LANGUAGE OverloadedStrings #-}
{-# LANGUAGE ScopedTypeVariables #-}

-- | The gateway run for real on this computer, with a stand-in for llama-server
-- and a test "phone" that pins the certificate and presents its own.
module Main (main) where

import Control.Concurrent
import Control.Exception
import Control.Monad
import Data.Aeson
import Data.Aeson.Types (parseMaybe)
import qualified Data.ByteString as B
import qualified Data.ByteString.Char8 as BC
import Data.ByteString.Builder (byteString)
import qualified Data.ByteString.Lazy as BL
import Data.Default (def)
import Data.IORef
import Data.List (isInfixOf)
import Data.Maybe (isNothing)
import Data.Text (Text)
import qualified Data.Text as T
import Data.Time
import qualified Network.Connection as C
import qualified Network.HTTP.Client as H
import Network.HTTP.Client.TLS (mkManagerSettings)
import Network.HTTP.Types
import qualified Network.TLS as TLS
import Network.TLS.Extra.Cipher (ciphersuite_default)
import Data.X509.Validation (FailedReason (UnknownCA))
import Network.Wai
import Network.Wai.Handler.Warp
import Network.Wai.Handler.WarpTLS (runTLSSocket)
import System.Exit
import System.Directory
import System.FilePath
import System.IO.Temp (withSystemTempDirectory)
import System.Process
import System.Timeout

import Lantern.Devices
import Lantern.Identity
import Lantern.Models
import Lantern.Names
import Lantern.Pairing
import Lantern.Server
import Lantern.Speech
import Lantern.Upstream

---------------------------------------------------------------- stand-in

data Stub = Stub
  { gap :: IORef Int            -- ^ microseconds between the two halves of a reply
  , asked :: IORef [Object]     -- ^ chat requests received, newest first
  , hungUp :: MVar ()           -- ^ filled when a long reply can no longer be written
  , modelName :: IORef Text
  }

qwenName :: Text
qwenName = "/home/u/models/Qwen4-35B-A3B-UD-Q4_K_M-00001-of-00003.gguf"

stubApp :: Stub -> Application
stubApp stub req respond = case pathInfo req of
  ["v1", "models"] -> do
    name <- readIORef (modelName stub)
    json (object ["data" .= [object ["id" .= name]]])
  ["props"] -> json (object ["chat_template" .= ("{% if x %}" :: Text)])
  ["slots"] -> json (object ["secret" .= True])
  ["v1", "chat", "completions"] -> do
    body <- strictRequestBody req
    forM_ (decode body) $ \o -> modifyIORef (asked stub) (o :)
    wait <- readIORef (gap stub)
    let endless = (decode body >>= parseMaybe (.: "forever")) == Just True
    -- silent before the first byte, as a model reading a long prompt is
    when ((decode body >>= parseMaybe (.: "slow")) == Just True) $ threadDelay 5000000
    respond $ responseStream ok200 [(hContentType, "text/event-stream")] $ \write flush -> do
      let say t = write (byteString t) >> flush
      if endless
        then forever (say "data: more\n\n" >> threadDelay 100000)
               `onException` tryPutMVar (hungUp stub) ()
        else say "data: one\n\n" >> threadDelay wait >> say "data: two\n\n"
  _ -> respond (responseLBS notFound404 [] "")
  where
    json v = respond (responseLBS ok200 [(hContentType, "application/json")] (encode v))

---------------------------------------------------------------- the phone

data Phone = Phone { name :: Text, cred :: TLS.Credential, mark :: Fingerprint }

openssl :: [String] -> IO ()
openssl args = do
  (ExitSuccess, _, _) <- readProcessWithExitCode "openssl" args ""
  pure ()

newKey :: FilePath -> String -> IO (FilePath, FilePath)
newKey dir base = do
  let cert = dir </> base <> "-cert.pem"
      key = dir </> base <> "-key.pem"
  openssl [ "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes"
          , "-days", "1", "-subj", "/CN=phone", "-keyout", key, "-out", cert ]
  pure (cert, key)

newPhone :: FilePath -> String -> IO Phone
newPhone dir base = do
  (cert, key) <- newKey dir base
  Right c@(chain, _) <- TLS.credentialLoadX509 cert key
  Just print' <- pure (fingerprintOf chain)
  pure (Phone (T.pack base) c print')

-- | A connection pool that trusts only the certificate with this fingerprint.
connectWith :: [TLS.Version] -> Fingerprint -> Maybe TLS.Credential -> IO H.Manager
connectWith versions trusted mine = do
  let params = (TLS.defaultParamsClient "127.0.0.1" "")
        { TLS.clientSupported = def { TLS.supportedVersions = versions, TLS.supportedCiphers = ciphersuite_default }
        , TLS.clientHooks = def
            { TLS.onServerCertificate = \_ _ _ chain ->
                pure [ UnknownCA | fingerprintOf chain /= Just trusted ]
            , TLS.onCertificateRequest = \_ -> pure mine
            }
        }
  H.newManager (mkManagerSettings (C.TLSSettings params) Nothing)
    { H.managerResponseTimeout = H.responseTimeoutMicro 20000000 }

---------------------------------------------------------------- running it

data Rig = Rig { rigEnv :: Env, stub :: Stub, base :: String, tmp :: FilePath }

withRig :: (Rig -> IO a) -> IO a
withRig use = withSystemTempDirectory "lantern" $ \tmp' -> do
  stub' <- Stub <$> newIORef 0 <*> newIORef [] <*> newEmptyMVar <*> newIORef qwenName
  testWithApplication (pure (stubApp stub')) $ \upstreamPort -> do
    identity' <- ensureIdentity tmp'
    env' <- Env tmp' identity' <$> newUpstream upstreamPort <*> newMVar ()
      <*> newSpeech (tmp' </> "speech")
    run' env' $ \port' -> use (Rig env' stub' ("https://127.0.0.1:" <> show port') tmp')
  where
    run' env' inner = do
      (port', sock) <- openFreePort
      ready <- newEmptyMVar
      -- a short timeout, to show that a quiet reply outlasts it
      let settings = setTimeout 2 . setHTTP2Disabled . setOnException (\_ _ -> pure ())
            . setBeforeMainLoop (putMVar ready ()) $ defaultSettings
      bracket (forkIO (runTLSSocket (tlsFor env') settings sock (application env'))) killThread $ \_ ->
        takeMVar ready >> inner port'

pinned :: Rig -> Fingerprint
pinned = ownFingerprint . identity . rigEnv

managerFor :: Rig -> Phone -> IO H.Manager
managerFor rig phone = connectWith [TLS.TLS13] (pinned rig) (Just (cred phone))

call :: Rig -> H.Manager -> Method -> String -> Maybe Value -> IO (Int, BL.ByteString)
call rig mgr verb path body = do
  req <- H.parseRequest (base rig <> path)
  res <- H.httpLbs req
    { H.method = verb, H.requestBody = H.RequestBodyLBS (maybe "" encode body) } mgr
  pure (statusCode (H.responseStatus res), H.responseBody res)

-- | The connection itself must fail: no HTTP answer of any kind.
refused :: IO a -> IO Bool
refused act = do
  result <- try act
  case result of
    Right _ -> pure False
    Left (_ :: H.HttpException) -> pure True

pairing :: Text -> Phone -> Maybe Value
pairing token phone = Just (object ["token" .= token, "name" .= name phone])

-- | What @pair@ does when you answer yes.
approve :: Rig -> IO ()
approve rig = do
  Just offer <- currentOffer (tmp rig)
  Just c <- pure (claim offer)
  addDevice (tmp rig) (claimName c) (claimFingerprint c)
  closeOffer (tmp rig)

pairFully :: Rig -> Phone -> IO H.Manager
pairFully rig phone = do
  token <- newOffer (tmp rig) lifetime
  mgr <- managerFor rig phone
  (202, _) <- call rig mgr "POST" "/pair" (pairing token phone)
  approve rig
  pure mgr

---------------------------------------------------------------- pretend speech

-- | Scripts in place of Whisper and Piper. Whisper "hears" what it was told and
-- the size of its file; Piper "says" the voice it was given and the text.
installSpeech :: FilePath -> IO ()
installSpeech home = do
  mapM_ (createDirectoryIfMissing True . (home </>)) ["bin", "venv/bin", "voices"]
  writeFile (home </> "whisper.bin") "model"
  script (home </> "bin/whisper-cli")
    [ "echo \" $*\"", "for last; do :; done", "echo \" $(wc -c < \"$last\")\"" ]
  script (home </> "venv/bin/piper") [ "printf '%s:' \"$(basename \"$2\")\"", "cat" ]
  forM_ ["en", "pt"] $ \l -> do
    writeFile (home </> "voices" </> l <> ".onnx") "voice"
    writeFile (home </> "voices" </> l <> ".onnx.json") "{\"audio\":{\"sample_rate\":22050}}"
  where
    script path body = do
      writeFile path (unlines ("#!/bin/sh" : body))
      getPermissions path >>= setPermissions path . setOwnerExecutable True

recording :: B.ByteString
recording = "RIFF\0\0\0\0WAVE" <> B.replicate 88 0

send :: Rig -> H.Manager -> String -> B.ByteString -> IO (Int, BL.ByteString)
send rig mgr path body = do
  req <- H.parseRequest (base rig <> path)
  res <- H.httpLbs req { H.method = "POST", H.requestBody = H.RequestBodyBS body } mgr
  pure (statusCode (H.responseStatus res), H.responseBody res)

---------------------------------------------------------------- checks

main :: IO ()
main = do
  failures <- newIORef (0 :: Int)
  let test what act = do
        ok <- act `catch` \(e :: SomeException) -> do
          putStrLn ("  " <> takeWhile (/= '\n') (show e))
          pure False
        putStrLn ((if ok then "ok      " else "FAILED  ") <> what)
        unless ok $ modifyIORef failures (+ 1)

  test "without a pairing offer, a new phone can't connect at all" $ withRig $ \rig -> do
    mgr <- managerFor rig =<< newPhone (tmp rig) "stranger"
    refused (call rig mgr "GET" "/v1/models" Nothing)

  test "with no certificate there is no connection, offer or not" $ withRig $ \rig -> do
    _ <- newOffer (tmp rig) lifetime
    mgr <- connectWith [TLS.TLS13] (pinned rig) Nothing
    refused (call rig mgr "GET" "/v1/models" Nothing)

  test "during an offer an unpaired phone still gets nothing" $ withRig $ \rig -> do
    _ <- newOffer (tmp rig) lifetime
    mgr <- managerFor rig =<< newPhone (tmp rig) "stranger"
    (a, _) <- call rig mgr "GET" "/v1/models" Nothing
    (b, _) <- call rig mgr "POST" "/v1/chat/completions" (Just (object []))
    seen <- readIORef (asked (stub rig))
    pure (a == 403 && b == 403 && null seen)

  test "a wrong token is refused" $ withRig $ \rig -> do
    _ <- newOffer (tmp rig) lifetime
    phone <- newPhone (tmp rig) "phone"
    mgr <- managerFor rig phone
    (status, _) <- call rig mgr "POST" "/pair" (pairing "nonsense" phone)
    pure (status == 403)

  test "an expired token is refused" $ withRig $ \rig -> do
    token <- newOffer (tmp rig) 1
    phone <- newPhone (tmp rig) "late"
    mgr <- managerFor rig phone
    -- connect in time, then present the token too late
    (403, _) <- call rig mgr "GET" "/pair/status" Nothing
    threadDelay 1500000
    again <- try (call rig mgr "POST" "/pair" (pairing token phone))
    direct <- claimOffer (tmp rig) token "late" (mark phone)
    pure $ not direct && case again of
      Left (_ :: H.HttpException) -> True
      Right (status, _) -> status == 403

  test "a token works once" $ withRig $ \rig -> do
    token <- newOffer (tmp rig) lifetime
    first <- newPhone (tmp rig) "first"
    second <- newPhone (tmp rig) "second"
    (one, _) <- managerFor rig first >>= \m -> call rig m "POST" "/pair" (pairing token first)
    (two, _) <- managerFor rig second >>= \m -> call rig m "POST" "/pair" (pairing token second)
    Just offer <- currentOffer (tmp rig)
    pure (one == 202 && two == 403 && fmap claimFingerprint (claim offer) == Just (mark first))

  test "a claim is not a pairing until you say yes" $ withRig $ \rig -> do
    token <- newOffer (tmp rig) lifetime
    phone <- newPhone (tmp rig) "phone"
    mgr <- managerFor rig phone
    _ <- call rig mgr "POST" "/pair" (pairing token phone)
    (before, _) <- call rig mgr "GET" "/v1/models" Nothing
    (waiting, _) <- call rig mgr "GET" "/pair/status" Nothing
    approve rig
    (done, _) <- call rig mgr "GET" "/pair/status" Nothing
    (after, _) <- call rig mgr "GET" "/v1/models" Nothing
    pure ((before, waiting, done, after) == (403, 202, 200, 200))

  test "pairing one phone lets in no other" $ withRig $ \rig -> do
    _ <- pairFully rig =<< newPhone (tmp rig) "mine"
    mgr <- managerFor rig =<< newPhone (tmp rig) "theirs"
    refused (call rig mgr "GET" "/v1/models" Nothing)

  test "revoking works at once, on an open connection and a new one" $ withRig $ \rig -> do
    phone <- newPhone (tmp rig) "lost"
    mgr <- pairFully rig phone
    (200, _) <- call rig mgr "GET" "/v1/models" Nothing
    Right _ <- revoke (tmp rig) "lost"
    open <- try (call rig mgr "GET" "/v1/models" Nothing)
    fresh <- managerFor rig phone >>= \m -> refused (call rig m "GET" "/v1/models" Nothing)
    pure $ fresh && case open of
      Left (_ :: H.HttpException) -> True
      Right (status, _) -> status == 403

  test "a paired certificate without its private key is useless" $ withRig $ \rig -> do
    mine <- newPhone (tmp rig) "mine"
    _ <- pairFully rig mine
    thief <- newPhone (tmp rig) "thief"
    let forged = (fst (cred mine), snd (cred thief))
    mgr <- connectWith [TLS.TLS13] (pinned rig) (Just forged)
    refused (call rig mgr "GET" "/v1/models" Nothing)

  test "a phone refuses a gateway with another certificate" $ withRig $ \rig -> do
    phone <- newPhone (tmp rig) "phone"
    _ <- pairFully rig phone
    other <- newPhone (tmp rig) "impostor"
    mgr <- connectWith [TLS.TLS13] (mark other) (Just (cred phone))
    refused (call rig mgr "GET" "/v1/models" Nothing)

  test "TLS 1.2 is refused" $ withRig $ \rig -> do
    phone <- newPhone (tmp rig) "old"
    _ <- pairFully rig phone
    mgr <- connectWith [TLS.TLS12] (pinned rig) (Just (cred phone))
    refused (call rig mgr "GET" "/v1/models" Nothing)

  test "only the listed paths reach llama-server" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    statuses <- forM [("GET", "/slots"), ("GET", "/props"), ("POST", "/props"), ("GET", "/v1/chat/completions")] $
      \(verb, path) -> fst <$> call rig mgr verb path Nothing
    pure (all (== 404) statuses)

  test "models come with readable names and their levels" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    (200, body) <- call rig mgr "GET" "/lantern/models" Nothing
    pure $ all (`isInfixOf` BC.unpack (BL.toStrict body))
      ["\"name\":\"Qwen4 35B\"", "\"levels\":[\"off\",\"low\",\"high\",\"xhigh\"]", "\"default_level\":\"high\""]

  test "a level is sent in the field the model reads" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    let say level = call rig mgr "POST" "/v1/chat/completions"
          (Just (object ["messages" .= ([] :: [Value]), "lantern_level" .= (level :: Text)]))
    (200, _) <- say "low"
    qwen : _ <- readIORef (asked (stub rig))
    writeIORef (modelName (stub rig)) "/home/u/models/inkling-Q4_K_M.gguf"
    (200, _) <- say "medium"
    inkling : _ <- readIORef (asked (stub rig))
    (wrong, _) <- say "xhigh"
    let has o key = parseMaybe (.: key) o :: Maybe Value
    pure $ has qwen "reasoning_effort" == Just "low" && isNothing (has qwen "lantern_level")
      && has inkling "chat_template_kwargs" == Just (object ["reasoning_effort" .= ("medium" :: Text)])
      && isNothing (has inkling "reasoning_effort") && wrong == 409

  test "a reply arrives as it is made, and outlasts a long silence" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    writeIORef (gap (stub rig)) 5000000
    req <- H.parseRequest (base rig <> "/v1/chat/completions")
    start <- getCurrentTime
    H.withResponse req { H.method = "POST", H.requestBody = "{}" } mgr $ \res -> do
      one <- H.brRead (H.responseBody res)
      early <- diffUTCTime <$> getCurrentTime <*> pure start
      rest <- B.concat <$> H.brConsume (H.responseBody res)
      pure (one == "data: one\n\n" && early < 3 && rest == "data: two\n\n")

  test "a model may also be silent before its first word" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    (status, body) <- call rig mgr "POST" "/v1/chat/completions" (Just (object ["slow" .= True]))
    pure (status == 200 && body == "data: one\n\ndata: two\n\n")

  test "cancelling on the phone stops llama-server" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    req <- H.parseRequest (base rig <> "/v1/chat/completions")
    H.withResponse req { H.method = "POST", H.requestBody = "{\"forever\":true}" } mgr $ \res ->
      void (H.brRead (H.responseBody res))
    maybe False (const True) <$> timeout 10000000 (takeMVar (hungUp (stub rig)))

  test "revoking ends a reply that is under way" $ withRig $ \rig -> do
    phone <- newPhone (tmp rig) "lost"
    mgr <- pairFully rig phone
    req <- H.parseRequest (base rig <> "/v1/chat/completions")
    H.withResponse req { H.method = "POST", H.requestBody = "{\"forever\":true}" } mgr $ \res -> do
      _ <- H.brRead (H.responseBody res)
      Right _ <- revoke (tmp rig) "lost"
      maybe False (const True) <$> timeout 10000000 (H.brConsume (H.responseBody res))

  test "with llama-server stopped, the phone is told so" $ withSystemTempDirectory "lantern" $ \dir' -> do
    up <- newUpstream 1
    phone <- newPhone dir' "phone"
    addDevice dir' "phone" (mark phone)
    Just paired <- authorise dir' (mark phone)
    listed <- models paired up
    said <- chat paired up (pure True) "{}" (pure . responseStatus)
    pure (responseStatus listed == badGateway502 && said == badGateway502)

  test "a phone's name can't write to your terminal" $
    pure (cleanName "Pixel\ESC[2J\r\nPair it? y" == "Pixel[2JPair it? y" && cleanName "\n" == "phone")

  test "names and levels" $ pure $
    modelTitle [qwenName] qwenName == "Qwen4 35B"
    && fmap field (levelsFor "my-model" "'xhigh' 'high' 'low' 'off'") == Just TopLevel
    && isNothing (levelsFor "llama-3" "{{ messages }}")

  test "an unpaired phone can't use speech" $ withRig $ \rig -> do
    installSpeech (tmp rig </> "speech")
    _ <- newOffer (tmp rig) lifetime
    mgr <- managerFor rig =<< newPhone (tmp rig) "stranger"
    (a, _) <- send rig mgr "/lantern/transcribe" recording
    (b, _) <- send rig mgr "/lantern/speak" "{\"text\":\"hi\"}"
    (c, _) <- call rig mgr "GET" "/lantern/speech" Nothing
    pure (all (== 403) [a, b, c])

  test "without the speech engines, the phone is told so" $ withRig $ \rig -> do
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    (200, what) <- call rig mgr "GET" "/lantern/speech" Nothing
    (b, _) <- send rig mgr "/lantern/speak" "{\"text\":\"hi\"}"
    pure (decode what == Just (object ["listen" .= False, "speak" .= ([] :: [Text])]) && b == 501)

  test "a recording comes back as text, and isn't kept" $ withRig $ \rig -> do
    installSpeech (tmp rig </> "speech")
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    let heard path = do
          (200, body) <- send rig mgr path recording
          Just said <- pure (decode body >>= parseMaybe (withObject "t" (.: "text")))
          pure (T.words said)
    given <- heard "/lantern/transcribe?language=pt"
    odd' <- heard "/lantern/transcribe?language=--help"
    let language ws = take 1 (drop 1 (dropWhile (/= "-l") ws))
        file = last (init given)
    kept <- doesFileExist (T.unpack file)
    pure (language given == ["pt"] && language odd' == ["auto"] && last given == "100" && not kept)

  test "only sound is given to Whisper" $ withRig $ \rig -> do
    installSpeech (tmp rig </> "speech")
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    (a, _) <- send rig mgr "/lantern/transcribe" (B.replicate 100 65)
    pure (a == 400)

  test "text comes back as a WAV in a voice of its language" $ withRig $ \rig -> do
    installSpeech (tmp rig </> "speech")
    mgr <- pairFully rig =<< newPhone (tmp rig) "phone"
    let say t = do
          (200, sound) <- send rig mgr "/lantern/speak" (BL.toStrict (encode (object ["text" .= (t :: Text)])))
          let bytes = BL.toStrict sound
          pure (B.take 4 bytes, BC.takeWhile (/= ':') (B.drop 44 bytes))
    pt <- say "Você não está com o que precisa?"
    en <- say "Is this what you wanted to hear?"
    removeFile (tmp rig </> "speech/voices/pt.onnx")
    only <- say "Não, obrigado."
    pure (map fst [pt, en, only] == ["RIFF", "RIFF", "RIFF"]
      && map snd [pt, en, only] == ["pt.onnx", "en.onnx", "en.onnx"])

  total <- readIORef failures
  if total == 0 then putStrLn "All gateway tests passed." else exitFailure
