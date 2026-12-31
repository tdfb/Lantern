{-# LANGUAGE OverloadedStrings #-}

-- | Which phones are paired. A 'PairedDevice' can only come from 'authorise',
-- so code that asks for one can't be reached without the check.
module Lantern.Devices
  ( Device (..), PairedDevice, deviceOf, authorise, listDevices, addDevice, revoke
  ) where

import Data.Aeson
import Data.List (partition)
import Data.Maybe (fromMaybe)
import Data.Text (Text)
import qualified Data.Text as T
import Data.Time
import System.FilePath

import Lantern.Identity
import Lantern.Store

data Device = Device
  { deviceName :: Text
  , deviceFingerprint :: Fingerprint
  , pairedAt :: UTCTime
  }

instance ToJSON Device where
  toJSON d = object
    ["name" .= deviceName d, "fingerprint" .= deviceFingerprint d, "paired" .= pairedAt d]

instance FromJSON Device where
  parseJSON = withObject "device" $ \o ->
    Device <$> o .: "name" <*> o .: "fingerprint" <*> o .: "paired"

newtype PairedDevice = PairedDevice Device

deviceOf :: PairedDevice -> Device
deviceOf (PairedDevice d) = d

file :: FilePath -> FilePath
file dir = dir </> "devices.json"

listDevices :: FilePath -> IO [Device]
listDevices dir = fromMaybe [] <$> readJson (file dir)

-- | Read afresh each time, so that revoking takes effect at once.
authorise :: FilePath -> Fingerprint -> IO (Maybe PairedDevice)
authorise dir print' = do
  devices <- listDevices dir
  pure (PairedDevice <$> lookup print' [ (deviceFingerprint d, d) | d <- devices ])

addDevice :: FilePath -> Text -> Fingerprint -> IO ()
addDevice dir name print' = do
  others <- filter ((/= print') . deviceFingerprint) <$> listDevices dir
  now <- getCurrentTime
  writeJson (file dir) (others ++ [Device name print' now])

-- | Forget the phone with this name, or whose fingerprint starts this way.
-- Gives the ones removed. Nothing happens unless exactly one matches.
revoke :: FilePath -> Text -> IO (Either [Device] Device)
revoke dir wanted = do
  (matching, rest) <- partition match <$> listDevices dir
  case matching of
    [one] -> writeJson (file dir) rest >> pure (Right one)
    several -> pure (Left several)
  where
    plain = T.toLower (T.filter (/= '-') wanted)
    match d = deviceName d == wanted
      || (T.length plain >= 8 && let Fingerprint f = deviceFingerprint d in plain `T.isPrefixOf` f)
