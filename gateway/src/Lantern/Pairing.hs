{-# LANGUAGE OverloadedStrings #-}

-- | Pairing a phone. @pair@ makes an offer that lasts a few minutes. One phone
-- may claim it with the token from the QR code, and you then say yes or no at
-- the terminal. The offer lives in a file that @pair@ and the gateway share.
module Lantern.Pairing
  ( Offer (..), Claim (..), lifetime, newOffer, currentOffer, claimOffer, closeOffer, cleanName
  ) where

import Crypto.Hash (Digest, SHA256, hash)
import Crypto.Random (getRandomBytes)
import Data.Aeson
import qualified Data.ByteString as B
import Data.ByteArray.Encoding (Base (Base64URLUnpadded), convertToBase)
import Data.Char (isPrint)
import Data.Text (Text)
import qualified Data.Text as T
import Data.Text.Encoding (decodeUtf8, encodeUtf8)
import Data.Time
import System.FilePath

import Lantern.Identity
import Lantern.Store

lifetime :: NominalDiffTime
lifetime = 5 * 60

data Claim = Claim { claimName :: Text, claimFingerprint :: Fingerprint }

data Offer = Offer
  { tokenHash :: Text        -- ^ the token itself is never written down
  , expires :: UTCTime
  , claim :: Maybe Claim
  }

instance ToJSON Claim where
  toJSON c = object ["name" .= claimName c, "fingerprint" .= claimFingerprint c]

instance FromJSON Claim where
  parseJSON = withObject "claim" $ \o -> Claim <$> o .: "name" <*> o .: "fingerprint"

instance ToJSON Offer where
  toJSON o = object ["token_sha256" .= tokenHash o, "expires" .= expires o, "claim" .= claim o]

instance FromJSON Offer where
  parseJSON = withObject "offer" $ \o ->
    Offer <$> o .: "token_sha256" <*> o .: "expires" <*> o .:? "claim"

file :: FilePath -> FilePath
file dir = dir </> "pairing.json"

hashed :: Text -> Text
hashed t = T.pack (show (hash (encodeUtf8 t) :: Digest SHA256))

-- | Start an offer and give its token. It replaces any earlier one.
newOffer :: FilePath -> NominalDiffTime -> IO Text
newOffer dir life = do
  secret <- getRandomBytes 32 :: IO B.ByteString
  let token = decodeUtf8 (convertToBase Base64URLUnpadded secret)
  now <- getCurrentTime
  writeJson (file dir) (Offer (hashed token) (addUTCTime life now) Nothing)
  pure token

-- | The offer, if one is open and in date.
currentOffer :: FilePath -> IO (Maybe Offer)
currentOffer dir = do
  found <- readJson (file dir)
  now <- getCurrentTime
  pure $ case found of
    Just o | now < expires o -> Just o
    _ -> Nothing

-- | A phone presents the token. True only for the first, in time, with the
-- right one. The caller must not run two of these at once.
claimOffer :: FilePath -> Text -> Text -> Fingerprint -> IO Bool
claimOffer dir token name print' = do
  offer <- currentOffer dir
  case offer of
    Just o | Nothing <- claim o, hashed token == tokenHash o -> do
      writeJson (file dir) o { claim = Just (Claim (cleanName name) print') }
      pure True
    _ -> pure False

closeOffer :: FilePath -> IO ()
closeOffer dir = remove (file dir)

-- | A phone chooses its own name and it is shown in your terminal, so keep only
-- what can't move the cursor or rewrite the line.
cleanName :: Text -> Text
cleanName name = case T.strip (T.take 40 (T.filter isPrint name)) of
  "" -> "phone"
  t -> t
