{-# LANGUAGE OverloadedStrings #-}
{-# LANGUAGE ScopedTypeVariables #-}

-- | Talking to llama-server, which stays on this computer. Each of these takes
-- the paired phone it is working for.
module Lantern.Upstream
  ( Upstream, newUpstream, models, chat, passModels, failure
  ) where

import Control.Exception
import Control.Monad
import Data.Aeson
import Data.Aeson.Types (parseMaybe)
import qualified Data.ByteString as B
import Data.ByteString.Builder (byteString)
import qualified Data.ByteString.Lazy as BL
import Data.IORef
import Data.Maybe (fromMaybe)
import Data.Text (Text)
import qualified Data.Text as T
import Data.Time
import qualified Network.HTTP.Client as H
import Network.HTTP.Types
import Network.Wai

import Lantern.Devices
import Lantern.Models

data Upstream = Upstream { manager :: H.Manager, port :: Int }

-- | Never goes through a proxy, whatever the environment says.
newUpstream :: Int -> IO Upstream
newUpstream n = do
  m <- H.newManager (H.managerSetProxy H.noProxy H.defaultManagerSettings)
  pure (Upstream m n)

request :: Upstream -> String -> IO H.Request
request up path = H.parseRequest ("http://127.0.0.1:" <> show (port up) <> path)

failure :: Status -> Text -> Response
failure status code =
  responseLBS status [(hContentType, "application/json")] (encode (object ["error" .= code]))

-- | llama-server is not running, or is between models.
noModel :: Response
noModel = failure badGateway502 "no_model"

ask :: Upstream -> String -> IO (H.Response BL.ByteString)
ask up path = do
  req <- request up path
  H.httpLbs req { H.responseTimeout = H.responseTimeoutMicro 10000000 } (manager up)

-- | The loaded models and the chat template, or Nothing if there is no server.
loaded :: Upstream -> IO (Maybe ([Text], Text))
loaded up = handle (\(_ :: H.HttpException) -> pure Nothing) $ do
  list <- ask up "/v1/models"
  if H.responseStatus list /= ok200 then pure Nothing else do
    props <- ask up "/props"
    let ids = fromMaybe [] (decode (H.responseBody list) >>= parseMaybe modelIds)
        template = fromMaybe "" (decode (H.responseBody props) >>= parseMaybe chatTemplate)
    pure (Just (ids, template))
  where
    modelIds = withObject "models" $ \o -> o .: "data" >>= mapM (withObject "model" (.: "id"))
    chatTemplate = withObject "props" (\o -> o .:? "chat_template" .!= "")

-- | For @GET \/lantern\/models@.
models :: PairedDevice -> Upstream -> IO Response
models _ up = do
  found <- loaded up
  pure $ case found of
    Nothing -> noModel
    Just (ids, template) -> responseLBS ok200 [(hContentType, "application/json")]
      (encode (object ["models" .= [ describe ids m template | m <- ids ]]))

-- | For @GET \/v1\/models@, unchanged.
passModels :: PairedDevice -> Upstream -> IO Response
passModels _ up = handle (\(_ :: H.HttpException) -> pure noModel) $ do
  res <- ask up "/v1/models"
  pure (responseLBS (H.responseStatus res) [(hContentType, "application/json")] (H.responseBody res))

-- | Send a chat request on and pass the answer back as it arrives. @still@ is
-- asked about once a second, so that revoking a phone ends its reply.
chat :: PairedDevice -> Upstream -> IO Bool -> BL.ByteString -> (Response -> IO a) -> IO a
chat _ up still body respond = case decode body of
  Nothing -> respond (failure badRequest400 "bad_request")
  Just asked -> do
    prepared <- withLevel asked
    case prepared of
      Left problem -> respond problem
      Right ready -> do
        base <- request up "/v1/chat/completions"
        let req = base
              { H.method = methodPost
              , H.requestHeaders = [(hContentType, "application/json")]
              , H.requestBody = H.RequestBodyLBS (encode ready)
              -- a model may think for a long time before its first word
              , H.responseTimeout = H.responseTimeoutNone
              }
        answered <- newIORef False
        let send res = do
              let kind = fromMaybe "application/json" (lookup hContentType (H.responseHeaders res))
              writeIORef answered True
              respond $ responseStream (H.responseStatus res)
                [(hContentType, kind), (hCacheControl, "no-cache")] (pipe (H.responseBody res))
        H.withResponse req (manager up) send `catch` \(e :: H.HttpException) -> do
          sent <- readIORef answered
          if sent then throwIO e else respond noModel
  where
    withLevel asked
      | not (hasLevel asked) = pure (Right asked)
      | otherwise = do
          found <- loaded up
          pure $ case found of
            Nothing -> Left noModel
            Just (ids, template) ->
              let model = case parseMaybe (.: "model") asked of
                    Just m | m `elem` ids -> m
                    _ -> T.concat (take 1 ids)
              in either (const (Left (failure conflict409 "level_not_offered"))) Right
                   (applyLevel (levelsFor model template) asked)
    hasLevel asked = parseMaybe (.: "lantern_level") asked /= (Nothing :: Maybe Value)

    pipe reader write flush = do
      checked <- newIORef =<< getCurrentTime
      _ <- flush
      let loop = do
            chunk <- H.brRead reader
            unless (B.null chunk) $ do
              now <- getCurrentTime
              before <- readIORef checked
              allowed <- if diffUTCTime now before < 1 then pure True else do
                writeIORef checked now
                still
              when allowed $ write (byteString chunk) >> flush >> loop
      loop
