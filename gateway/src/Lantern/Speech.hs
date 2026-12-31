{-# LANGUAGE OverloadedStrings #-}
{-# LANGUAGE ScopedTypeVariables #-}

-- | Hearing and talking, done by Whisper and Piper on this computer (see
-- deploy/speech.sh). Each runs only while it is wanted. Nothing a phone sends
-- ends up on a command line, and audio is only ever held in memory.
module Lantern.Speech
  ( Speech, newSpeech, speechDir
  , Language (..), languageNamed, guessLanguage
  , Problem (..), canListen, voices, transcribe, speak
  ) where

import Control.Concurrent.MVar
import Control.Exception
import Data.Aeson
import Data.Aeson.Types (parseMaybe)
import Data.Bits
import qualified Data.ByteString as B
import Data.ByteString.Builder
import qualified Data.ByteString.Lazy as BL
import Data.Char (isLetter, isSpace)
import Data.List (find)
import Data.Maybe (fromMaybe)
import Data.Text (Text)
import qualified Data.Text as T
import qualified Data.Text.Encoding as TE
import Data.Text.Encoding.Error (lenientDecode)
import GHC.Conc (getNumProcessors)
import System.Directory
import System.Environment (lookupEnv)
import System.Exit
import System.FilePath
import System.IO
import System.Process
import System.Timeout (timeout)

data Speech = Speech
  { home :: FilePath
  , turn :: MVar ()  -- ^ one job at a time: each wants the whole processor
  }

newSpeech :: FilePath -> IO Speech
newSpeech at = Speech at <$> newMVar ()

-- | Where deploy/speech.sh puts things.
speechDir :: IO FilePath
speechDir = getXdgDirectory XdgData "local-speech"

data Language = English | Portuguese
  deriving (Eq, Show)

code :: Language -> String
code English = "en"
code Portuguese = "pt"

languageNamed :: Text -> Maybe Language
languageNamed t = find ((== T.unpack t) . code) [English, Portuguese]

-- | Which of the two a piece of text is in, by its commonest words.
guessLanguage :: Text -> Language
guessLanguage text
  | score portuguese + accented > score english = Portuguese
  | otherwise = English
  where
    said = T.split (not . isLetter) (T.toLower text)
    score common = length (filter (`elem` common) said)
    accented = T.length (T.filter (`elem` ("ãõçáéíóúâêô" :: String)) (T.toLower text))
    english = T.words
      "the and of to is in that it you for with are this be on not or as have your can \
      \will but from an was if what how"
    portuguese = T.words
      "que não uma um de da para com você é os em na por mais como mas isso está são \
      \ou ao ele ela seu sua muito também já foi ser tem então obrigado sim"

data Problem
  = NotInstalled
  | BadAudio
  | Failed String  -- ^ for the log
  deriving (Eq, Show)

-- | The Whisper program and model, if both are there.
listener :: Speech -> IO (Maybe (FilePath, FilePath))
listener s = do
  let own = home s </> "bin" </> "whisper-cli"
      model = home s </> "whisper.bin"
  built <- doesFileExist own
  program <- if built then pure (Just own) else findExecutable "whisper-cli"
  there <- doesFileExist model
  pure (if there then (,model) <$> program else Nothing)

-- | Piper and the voice for one language, if both are there.
voice :: Speech -> Language -> IO (Maybe (FilePath, FilePath))
voice s language = do
  let program = home s </> "venv" </> "bin" </> "piper"
      model = home s </> "voices" </> code language <.> "onnx"
  there <- mapM doesFileExist [program, model, model <.> "json"]
  pure (if and there then Just (program, model) else Nothing)

canListen :: Speech -> IO Bool
canListen s = maybe False (const True) <$> listener s

voices :: Speech -> IO [Text]
voices s = concat <$> mapM one [English, Portuguese]
  where one l = maybe [] (const [T.pack (code l)]) <$> voice s l

-- | What was said in a WAV recording. Without a language, Whisper works out
-- which it was, which takes it about twice as long.
transcribe :: Speech -> Maybe Language -> B.ByteString -> IO (Either Problem Text)
transcribe s language audio
  | not (isWav audio) = pure (Left BadAudio)
  | otherwise = listener s >>= \case
      Nothing -> pure (Left NotInstalled)
      Just (program, model) -> withMVar (turn s) $ \_ -> withAudioFile audio $ \path -> do
        cores <- getNumProcessors
        heard <- run program
          [ "-m", model, "-l", maybe "auto" code language, "-t", show (max 1 (min 6 cores))
          -- flash attention garbles words with some models
          , "-nfa", "-nt", "-np", "-f", path ] ""
        pure (spoken . TE.decodeUtf8With lenientDecode <$> heard)

-- | Whisper writes noises as "[Music]" or "(coughs)": on their own, that is
-- silence.
spoken :: Text -> Text
spoken text
  | all noise (T.lines said) = ""
  | otherwise = said
  where
    said = T.strip (T.unwords (filter (not . T.null) (map T.strip (T.lines text))))
    noise line = any (\(a, z) -> a `T.isPrefixOf` line && z `T.isSuffixOf` line) [("[", "]"), ("(", ")")]

isWav :: B.ByteString -> Bool
isWav b = B.length b > 44 && B.take 4 b == "RIFF" && B.take 4 (B.drop 8 b) == "WAVE"

-- | The recording as a file only you can read, in memory where the system
-- offers that, and gone afterwards.
withAudioFile :: B.ByteString -> (FilePath -> IO a) -> IO a
withAudioFile audio use = do
  place <- lookupEnv "XDG_RUNTIME_DIR" >>= maybe getTemporaryDirectory pure
  bracket (openBinaryTempFile place "lantern.wav")
    (\(path, handle) -> hClose handle >> removeFile path)
    (\(path, handle) -> B.hPut handle audio >> hClose handle >> use path)

-- | The text read aloud, as a WAV. A language with no voice gets the other.
speak :: Speech -> Maybe Language -> Text -> IO (Either Problem BL.ByteString)
speak s language text = do
  let wanted = fromMaybe (guessLanguage text) language
  found <- mapM (voice s) [wanted, if wanted == English then Portuguese else English]
  case [ v | Just v <- found ] of
    [] -> pure (Left NotInstalled)
    (program, model) : _ -> sampleRate (model <.> "json") >>= \case
      Nothing -> pure (Left (Failed ("no sample rate in " <> model <> ".json")))
      Just rate -> withMVar (turn s) $ \_ ->
        fmap (wav rate) <$> run program ["-m", model, "--output-raw"] (TE.encodeUtf8 (printable text))
  where
    printable = T.filter (\c -> c >= ' ' || isSpace c)

sampleRate :: FilePath -> IO (Maybe Int)
sampleRate path = (>>= parseMaybe rate) <$> decodeFileStrict path
  where rate = withObject "voice" (\o -> o .: "audio" >>= (.: "sample_rate"))

-- | Sixteen-bit mono samples with the header that says so.
wav :: Int -> B.ByteString -> BL.ByteString
wav rate samples = toLazyByteString $
  "RIFF" <> word32LE (36 + size) <> "WAVEfmt " <> word32LE 16 <> word16LE 1 <> word16LE 1
  <> word32LE (fromIntegral rate) <> word32LE (fromIntegral (rate `shiftL` 1)) <> word16LE 2
  <> word16LE 16 <> "data" <> word32LE size <> byteString samples
  where size = fromIntegral (B.length samples)

-- | Run a program, give it @input@ and collect what it writes. It is stopped
-- after two minutes, or if the request is given up.
run :: FilePath -> [String] -> B.ByteString -> IO (Either Problem B.ByteString)
run program args input = handle (\(e :: IOException) -> pure (Left (Failed (show e)))) $
  withFile "/dev/null" WriteMode $ \nowhere ->
    withCreateProcess (proc program args)
      { std_in = CreatePipe, std_out = CreatePipe, std_err = UseHandle nowhere } $
      \(Just to) (Just from) _ process -> do
        done <- timeout 120000000 $ do
          -- it may stop reading early: its exit code says what happened
          handle (\(_ :: IOException) -> pure ()) (B.hPut to input >> hClose to)
          out <- B.hGetContents from
          (,) out <$> waitForProcess process
        pure $ case done of
          Nothing -> Left (Failed (takeFileName program <> " took too long"))
          Just (out, ExitSuccess) -> Right out
          Just (_, ExitFailure n) -> Left (Failed (takeFileName program <> " failed with " <> show n))
