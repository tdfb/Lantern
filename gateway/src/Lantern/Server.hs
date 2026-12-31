{-# LANGUAGE OverloadedStrings #-}

-- | The part that faces your network: TLS 1.3 with a certificate on both sides,
-- and a short list of things a paired phone may ask for.
module Lantern.Server
  ( Env (..), application, tlsFor
  ) where

import Control.Concurrent.MVar
import Data.Aeson
import Data.Aeson.Types (parseMaybe)
import qualified Data.ByteString as B
import qualified Data.ByteString.Lazy as BL
import Data.Maybe (isJust)
import Data.Aeson.Types (Parser)
import Data.Text (Text)
import qualified Data.Text as T
import Data.Text.Encoding (decodeLatin1)
import System.IO
import Network.HTTP.Types
import qualified Network.TLS as TLS
import Network.Wai
import Network.Wai.Handler.Warp (clientCertificate)
import Network.Wai.Handler.WarpTLS

import Lantern.Devices
import Lantern.Identity
import Lantern.Pairing
import Lantern.Speech
import Lantern.Upstream

data Env = Env
  { dir :: FilePath
  , identity :: Identity
  , upstream :: Upstream
  , claiming :: MVar ()  -- ^ one claim of a pairing offer at a time
  , speech :: Speech
  }

-- | A client must prove it holds the key of a certificate. Outside a pairing
-- window the handshake itself fails for a phone that isn't paired.
tlsFor :: Env -> TLSSettings
tlsFor env = (tlsSettings (certFile (identity env)) (keyFile (identity env)))
  { tlsAllowedVersions = [TLS.TLS13]
  , tlsWantClientCert = True
  , tlsServerHooks = TLS.defaultServerHooks { TLS.onClientCertificate = admit }
  }
  where
    admit chain = case fingerprintOf chain of
      Nothing -> pure (TLS.CertificateUsageReject TLS.CertificateRejectAbsent)
      Just print' -> do
        paired <- authorise (dir env) print'
        offer <- currentOffer (dir env)
        pure $ if isJust paired || isJust offer
          then TLS.CertificateUsageAccept
          else TLS.CertificateUsageReject TLS.CertificateRejectUnknownCA

application :: Env -> Application
application env req respond = case clientCertificate req >>= fingerprintOf of
  -- TLS has already turned these away; never count on one check alone
  Nothing -> respond (failure forbidden403 "no_certificate")
  Just print' -> case route of
    ("POST", ["pair"]) -> pair print'
    ("GET", ["pair", "status"]) -> pairingStatus print'
    _ -> authorise (dir env) print' >>= \case
      Nothing -> respond (failure forbidden403 "not_paired")
      Just phone -> paired phone print'
  where
    route = (requestMethod req, pathInfo req)

    paired phone print' = case route of
      ("GET", ["v1", "models"]) -> passModels phone (upstream env) >>= respond
      ("GET", ["lantern", "models"]) -> models phone (upstream env) >>= respond
      ("POST", ["v1", "chat", "completions"]) -> withBody (8 * 1024 * 1024) $ \body ->
        chat phone (upstream env) (isJust <$> authorise (dir env) print') body respond
      ("GET", ["lantern", "speech"]) -> do
        listens <- canListen (speech env)
        speaks <- voices (speech env)
        respond (json (object ["listen" .= listens, "speak" .= speaks]))
      -- four minutes of 16 kHz sound
      ("POST", ["lantern", "transcribe"]) -> withBody (8 * 1024 * 1024) $ \body -> do
        let language = lookup "language" (queryString req) >>= id >>= languageNamed . decodeLatin1
        transcribe (speech env) language (BL.toStrict body) >>=
          answer (\text -> json (object ["text" .= text]))
      ("POST", ["lantern", "speak"]) -> withBody (32 * 1024) $ \body ->
        case decode body >>= parseMaybe (withObject "speak" (.: "text")) of
          Just text | not (T.null (T.strip text)) -> speak (speech env) Nothing text >>=
            answer (responseLBS ok200 [(hContentType, "audio/wav")])
          _ -> respond (failure badRequest400 "bad_request")
      _ -> respond (failure notFound404 "not_found")

    json = responseLBS ok200 [(hContentType, "application/json")] . encode

    answer good = \case
      Right done -> respond (good done)
      Left NotInstalled -> respond (failure notImplemented501 "no_speech")
      Left BadAudio -> respond (failure badRequest400 "bad_audio")
      Left (Failed why) -> do
        hPutStrLn stderr ("speech: " <> why)
        respond (failure internalServerError500 "speech_failed")

    pair print' = withBody 4096 $ \body ->
      case decode body >>= parseMaybe parse of
        Nothing -> respond (failure badRequest400 "bad_request")
        Just (token, name) -> do
          taken <- withMVar (claiming env) $ \_ -> claimOffer (dir env) token name print'
          respond $ if taken then waiting else failure forbidden403 "refused"
      where
        parse :: Value -> Parser (Text, Text)
        parse = withObject "pair" $ \o -> (,) <$> o .: "token" <*> o .: "name"

    pairingStatus print' = do
      done <- authorise (dir env) print'
      offer <- currentOffer (dir env)
      respond $ case (done, offer >>= claim) of
        (Just _, _) -> responseLBS ok200 [(hContentType, "application/json")] "{\"status\":\"paired\"}"
        (_, Just c) | claimFingerprint c == print' -> waiting
        _ -> failure forbidden403 "refused"

    waiting = responseLBS accepted202 [(hContentType, "application/json")] "{\"status\":\"waiting\"}"

    withBody limit use = read' 0 [] >>= maybe (respond (failure requestEntityTooLarge413 "too_large")) use
      where
        read' n chunks = getRequestBodyChunk req >>= \chunk ->
          let total = n + B.length chunk
          in if B.null chunk then pure (Just (BL.fromChunks (reverse chunks)))
             else if total > limit then pure Nothing
             else read' total (chunk : chunks)
