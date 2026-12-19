package io.github.nativra.sample.screens.physical

/** Swift's app delegate calls these on the main queue, passing only pre-sanitized metadata. */
object PhysicalApnsBridge {
    fun configure(variant: String) { ApnsDiagnostics.configure(variant) }

    fun registerAttempted(count: Int, wasMainThread: Boolean, timestamp: String) {
        ApnsDiagnostics.recordRegistrationAttempt(count, wasMainThread, timestamp)
    }

    fun registered(byteLength: Int, sha256Prefix: String, wasMainThread: Boolean, timestamp: String) {
        ApnsDiagnostics.receive(timestamp, "apns-registered", "${sanitizedApnsToken(byteLength, sha256Prefix)} callbackWasMainThread=$wasMainThread")
    }

    fun failed(domain: String, code: Long, description: String, wasMainThread: Boolean, timestamp: String) {
        ApnsDiagnostics.receive(timestamp, "apns-failed", "domain=$domain code=$code description=${sanitizeDiagnostic(description)} callbackWasMainThread=$wasMainThread")
    }
}
