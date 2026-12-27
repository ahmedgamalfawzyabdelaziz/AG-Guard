package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

/**
 * Pure consent decision, unit-tested: turning inspection ON needs
 * the consent explanation only when no CA exists yet and the user
 * has not already agreed this session. Turning OFF never asks, and
 * a user who already has a CA (generated under an earlier consent)
 * toggles directly.
 */
internal fun inspectionConsentNeeded(
    turningOn: Boolean,
    caGenerated: Boolean,
    consentGiven: Boolean,
): Boolean = turningOn && !caGenerated && !consentGiven

/**
 * Pure display decision, unit-tested: the inspection switch reads
 * ON only when a certificate actually exists. After the
 * certificate is deleted (or before one is created) the switch
 * must not look enabled with nothing behind it, whatever stale
 * preference an older version left stored.
 */
internal fun inspectionToggleChecked(
    inspectionEnabled: Boolean,
    caGenerated: Boolean,
): Boolean = inspectionEnabled && caGenerated

/** The three honest choices in the import-consent dialog. */
internal enum class ConsentImportChoice {
    IMPORT_WITH_INSPECTION,
    IMPORT_WITHOUT_INSPECTION,
    CANCEL_IMPORT,
}

/**
 * Pure decision, unit-tested: what a consent-dialog choice does
 * to a pending backup import — the inspection flag to import
 * with, or null when the import is cancelled and nothing at all
 * is applied. Cancelling must never silently import.
 */
internal fun consentImportInspectionFlag(
    choice: ConsentImportChoice,
): Boolean? = when (choice) {
    ConsentImportChoice.IMPORT_WITH_INSPECTION -> true
    ConsentImportChoice.IMPORT_WITHOUT_INSPECTION -> false
    ConsentImportChoice.CANCEL_IMPORT -> null
}
