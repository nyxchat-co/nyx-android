package com.nyx.nyxchat.domain.tor

/** Tor was asked to start before the person chose a privacy level. */
class LevelNotChosenException : Exception("No privacy level is chosen")
