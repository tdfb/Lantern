{-# LANGUAGE OverloadedStrings #-}

-- | What to call a model on screen, taken from Hermit. llama-server calls a model by its file's
-- path, which is cut down here to what tells models apart. The server is always
-- sent the name it gave.
module Lantern.Names (modelTitle) where

import Data.Char (isDigit)
import Data.Text (Text)
import qualified Data.Text as T

-- | A model's title, given every model on offer. A .gguf path such as
-- @/m/Qwen4-35B-A3B-UD-Q4_K_M-00001-of-00003.gguf@ reads as @Qwen4 35B@.
-- Abliterated and uncensored models are marked. Two that would read alike also
-- show their quantisation, or failing that their full names. Other names, such
-- as Ollama's, are left alone.
modelTitle :: [Text] -> Text -> Text
modelTitle others model
  | unique fst = fst (forms model)
  | unique snd = snd (forms model)
  | otherwise = model
  where
    unique pick = and [ pick (forms o) /= pick (forms model) | o <- others, o /= model ]

-- | The short title, and the one with the quantisation.
forms :: Text -> (Text, Text)
forms model
  | ".gguf" `T.isSuffixOf` lower && not (T.null file) = (say marks, say (marks ++ quant))
  | otherwise = (model, model)
  where
    lower = T.toLower model
    file = unsharded (T.dropEnd 5 (T.takeWhileEnd (\c -> c /= '/' && c /= '\\') model))
    (quants, rest) = quantisation (tokens file)
    quant = [ T.intercalate "_" quants | not (null quants) ]
    name = case [ size t | t <- rest, not (packaging t) ] of
      [] -> file
      kept -> T.unwords kept
    say [] = name
    say notes = name <> " (" <> T.intercalate ", " notes <> ")"
    -- looked for in the whole path: a download's folder may say what its file doesn't
    marks = [ mark | (mark, signs) <- known, any (`T.isInfixOf` lower) signs ]

-- | Words that say a model's refusals were trained or cut out.
known :: [(Text, [Text])]
known =
  [ ("Abliterated", ["abliterat", "obliterated", "heretic", "derestricted"])
  , ("Uncensored", ["uncensored", "decensored"]) ]

-- | A model split into parts ends in -00001-of-00005.
unsharded :: Text -> Text
unsharded file =
  let (front, total) = T.breakOnEnd "-of-" file
      (kept, part) = T.breakOnEnd "-" (T.dropEnd 4 front)
  in if digits total && digits part && not (T.null kept) then T.dropEnd 1 kept else file

-- | The words of a file name. A dot between digits belongs to a version number.
tokens :: Text -> [Text]
tokens = filter (not . T.null) . T.split (`elem` ['-', '_', ' ']) . T.pack . split ' ' . T.unpack
  where
    split before ('.' : after : more)
      | not (isDigit before && isDigit after) = ' ' : split '.' (after : more)
    split _ (c : more) = c : split c more
    split _ [] = []

-- | Take out the first quantisation, such as Q4 K M, IQ3 S or BF16.
quantisation :: [Text] -> ([Text], [Text])
quantisation ts = case break (starts . T.toLower) ts of
  (before, q : after) ->
    let (suffix, more) = span ((`elem` suffixes) . T.toLower) after
    in (q : suffix, before ++ more)
  _ -> ([], ts)
  where
    starts t = t `elem` ["f16", "f32", "bf16", "fp16", "fp8", "nvfp4", "mxfp4", "int4", "int8", "4bit", "8bit"]
      || any (\p -> maybe False digits (T.stripPrefix p t)) ["q", "iq", "tq"]
    suffixes = ["k", "m", "s", "l", "xs", "xl", "xxs", "xxl", "nl", "0", "1"]

-- | Words about how a file was made, or already said by a mark.
packaging :: Text -> Bool
packaging token =
  t `elem` ["gguf", "ud", "i1", "imatrix", "instruct", "it"]
    || mixture
    || any (any (`T.isInfixOf` t) . snd) known
  where
    t = T.toLower token
    -- A3B: how much of a mixture-of-experts model works at once
    mixture = maybe False number (T.stripPrefix "a" t >>= T.stripSuffix "b")

-- | 35b reads as 35B, and 8x7b as 8x7B.
size :: Text -> Text
size t = case T.unsnoc t of
  Just (amount, unit)
    | unit `elem` ['b', 'm'], startsWithDigit amount, T.all (\c -> isDigit c || c `elem` ['.', 'x']) amount ->
        amount <> T.toUpper (T.singleton unit)
  _ -> t
  where startsWithDigit = maybe False (isDigit . fst) . T.uncons

digits, number :: Text -> Bool
digits t = not (T.null t) && T.all isDigit t
number t = not (T.null t) && T.all (\c -> isDigit c || c == '.') t
