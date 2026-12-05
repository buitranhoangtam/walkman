package com.alexmercerind.audire.native

object ShazamSignature {
    init {
        try {
            System.loadLibrary("shazam_signature_jni")
        } catch (e: UnsatisfiedLinkError) {
            e.printStackTrace()
        }
    }

    @JvmStatic
    external fun create(input: ShortArray): String
}
