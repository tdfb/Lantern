{-# LANGUAGE OverloadedStrings #-}

-- | What is particular to each model: its name on screen, the levels of thought
-- it offers, and the field a request uses to ask for one. The phone only ever
-- names a level.
module Lantern.Models
  ( Levels (..), Field (..), levelsFor, applyLevel, describe
  ) where

import Data.Aeson
import qualified Data.Aeson.KeyMap as KM
import Data.Text (Text)
import qualified Data.Text as T

import Lantern.Names

data Field
  = TopLevel  -- ^ @"reasoning_effort": "low"@
  | InKwargs  -- ^ @"chat_template_kwargs": {"reasoning_effort": "low"}@
  deriving (Eq, Show)

data Levels = Levels
  { field :: Field
  , levels :: [Text]
  , usual :: Text
  }

-- | Told from the model's name, and for a renamed Qwen4 from the levels its
-- chat template says it accepts.
levelsFor :: Text -> Text -> Maybe Levels
levelsFor model template
  | "inkling" `T.isInfixOf` name = Just (Levels InKwargs ["low", "medium", "high"] "high")
  | "qwen4" `T.isInfixOf` name || all (`T.isInfixOf` template) ["'xhigh'", "'high'", "'low'", "'off'"] =
      Just (Levels TopLevel ["off", "low", "high", "xhigh"] "high")
  | otherwise = Nothing
  where name = T.toLower model

-- | One model as the phone is told about it.
describe :: [Text] -> Text -> Text -> Value
describe every model template = object $
  [ "id" .= model, "name" .= modelTitle every model ]
  ++ maybe [] (\l -> ["levels" .= levels l, "default_level" .= usual l]) (levelsFor model template)

-- | Swap the phone's @lantern_level@ for whatever this model reads. Left is a
-- level the running model doesn't offer.
applyLevel :: Maybe Levels -> Object -> Either Text Object
applyLevel offered request = case KM.lookup levelKey request of
  Nothing -> Right request
  Just (String level)
    | Just l <- offered, level `elem` levels l -> Right (put (field l) level (KM.delete levelKey request))
    | otherwise -> Left level
  Just _ -> Left ""
  where
    levelKey = "lantern_level" :: Key
    put TopLevel level = KM.insert "reasoning_effort" (String level)
    put InKwargs level = KM.insert "chat_template_kwargs" (object ["reasoning_effort" .= level])
