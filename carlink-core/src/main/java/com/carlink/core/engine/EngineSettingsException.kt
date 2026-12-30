package com.carlink.core.engine

/** An engine did not take the session's settings: starting it now would run it with the last session's. */
class EngineSettingsException(message: String) : Exception(message)
