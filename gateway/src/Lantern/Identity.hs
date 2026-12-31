{-# LANGUAGE OverloadedStrings #-}

-- | The gateway's key and certificate, and how certificates are told apart.
-- Nothing here is home-made: openssl makes the key and SHA-256 names it.
{-# LANGUAGE DerivingStrategies #-}

module Lantern.Identity
  ( Fingerprint (..), fingerprintOf, shortCode, Identity (..), ensureIdentity
  ) where

import Control.Monad
import Crypto.Hash (Digest, SHA256, hash)
import Data.Aeson (FromJSON, ToJSON)
import Data.Text (Text)
import qualified Data.Text as T
import Data.X509
import qualified Network.TLS as TLS
import System.Directory
import System.Exit
import System.FilePath
import System.Posix.Files (setFileMode)
import System.Process

import Lantern.Store

-- | SHA-256 of a certificate's DER bytes, in hex.
newtype Fingerprint = Fingerprint Text
  deriving newtype (Eq, Show, FromJSON, ToJSON)

-- | The fingerprint of the certificate that was proved, the first in its chain.
fingerprintOf :: CertificateChain -> Maybe Fingerprint
fingerprintOf (CertificateChain (leaf : _)) =
  Just (Fingerprint (T.pack (show (hash (encodeSignedObject leaf) :: Digest SHA256))))
fingerprintOf _ = Nothing

-- | Enough of a fingerprint to compare by eye, between phone and terminal.
shortCode :: Fingerprint -> Text
shortCode (Fingerprint f) = T.toUpper (T.intercalate "-" (T.chunksOf 4 (T.take 12 f)))

data Identity = Identity
  { certFile, keyFile :: FilePath
  , ownFingerprint :: Fingerprint
  }

-- | Load the gateway's identity, making it on the first run.
ensureIdentity :: FilePath -> IO Identity
ensureIdentity dir = do
  ensureDir dir
  let cert = dir </> "gateway-cert.pem"
      key = dir </> "gateway-key.pem"
  have <- (&&) <$> doesFileExist cert <*> doesFileExist key
  unless have $ do
    (code, _, err) <- readProcessWithExitCode "openssl"
      [ "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-sha256"
      , "-nodes", "-days", "3650", "-subj", "/CN=lantern-gateway", "-keyout", key, "-out", cert ] ""
    unless (code == ExitSuccess) $ die ("openssl could not make the gateway's key:\n" <> err)
    setFileMode key 0o600
  loaded <- TLS.credentialLoadX509 cert key
  case loaded of
    Right (chain, _) | Just print' <- fingerprintOf chain -> pure (Identity cert key print')
    _ -> die ("Can't read the gateway's key and certificate in " <> dir)
