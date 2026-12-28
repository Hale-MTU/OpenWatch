package tech.mmarca.openwatch.devices.fitbit

/** What a session with a tracker fails with. A message says what happened, never a value. */
public open class FitbitException(message: String) : Exception(message)

/**
 * The tracker asked for a key that was not given: the one numbered [keyId], or, when null, none a
 * mobile-data key answers, as a tracker that was never set up does.
 */
public class FitbitNoKeyException(public val keyId: String?) :
    FitbitException(if (keyId == null) "the tracker asked for no mobile-data key" else "the tracker asked for another key")

/** The key has the number the tracker asked for, and is not the tracker's. */
public class FitbitKeyRefusedException : FitbitException("the tracker's proof does not match the key")

/** The tracker went silent at [step]. */
public class FitbitTimeoutException(public val step: String) : FitbitException("no answer: $step")

/** The session ended under whoever used it. */
public class FitbitSessionLostException(message: String) : FitbitException(message)

/** The tracker answered a request with a refusal, or with something this version cannot read. */
public open class FitbitAnswerException(message: String) : FitbitException(message)

/** The tracker refused a request. One still on its setup screen refuses what it measures. */
public class FitbitRefusalException(message: String) : FitbitAnswerException(message)
