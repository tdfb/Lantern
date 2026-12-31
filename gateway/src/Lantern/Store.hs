{-# LANGUAGE ScopedTypeVariables #-}

-- | Where the gateway keeps its files. Everything is readable by you alone.
module Lantern.Store
  ( configDir, ensureDir, readJson, writeJson, remove
  ) where

import Control.Exception
import Data.Aeson
import qualified Data.ByteString as B
import qualified Data.ByteString.Lazy as BL
import System.Directory
import System.FilePath
import System.IO
import System.IO.Error (isDoesNotExistError)
import System.Posix.Files (setFileMode)

configDir :: IO FilePath
configDir = getXdgDirectory XdgConfig "lantern"

ensureDir :: FilePath -> IO ()
ensureDir dir = do
  createDirectoryIfMissing True dir
  setFileMode dir 0o700

-- | Nothing if there is no such file. A file that can't be read as what it
-- should be is an error: guessing at who is paired would be worse than stopping.
readJson :: FromJSON a => FilePath -> IO (Maybe a)
readJson path = do
  bytes <- tryJust (\e -> if isDoesNotExistError e then Just () else Nothing) (B.readFile path)
  case bytes of
    Left () -> pure Nothing
    Right raw -> either (throwIO . userError . ((path <> ": ") <>)) (pure . Just) (eitherDecodeStrict raw)

-- | Write beside the file, then rename over it, so no reader sees half of it.
writeJson :: ToJSON a => FilePath -> a -> IO ()
writeJson path value = do
  (tmp, h) <- openBinaryTempFile (takeDirectory path) "new.tmp"
  BL.hPut h (encode value)
  hClose h
  renameFile tmp path

remove :: FilePath -> IO ()
remove path = removeFile path `catch` \(e :: IOException) ->
  if isDoesNotExistError e then pure () else throwIO e
