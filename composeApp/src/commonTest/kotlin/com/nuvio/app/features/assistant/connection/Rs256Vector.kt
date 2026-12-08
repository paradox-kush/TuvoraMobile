package com.nuvio.app.features.assistant.connection

/**
 * An RS256 vector made with OpenSSL (openssl dgst -sha256 -sign, a fresh 2048-bit key, exponent 65537, message
 * "header.payload"). Both platform verifiers (JCA on Android, Security.framework on iOS) must accept it and refuse
 * any change to the message or signature.
 */
object Rs256Vector {
    const val MESSAGE = "header.payload"
    const val EXPONENT_HEX = "010001"
    val MODULUS_HEX: String = (
        "ed3fb56e2b31d49f07057fd9db70683e33feddd68fa647a6ebf6ff7ddd2880badd02b25ccefa5c0bf78c952a45eade4e" +
        "764ace345e9f27a3534d6d2856ad3bb02428aae4458c39b1e4abe33bb53d3eea5de774d1ba9f94fbd575382a79310801" +
        "e811a637aacac5449b6a88c22f61f96f733ed4aee0c1fede8df8c6d9d2c05e5f4f2ac5d47abf337cf725ab65f22419af" +
        "196798611a43bc3ecac2ad7377b4cd58ab710b8c4c41163768a1c63e1d38e112c66cfd3e0140649c5d46a3275ae0c3ae" +
        "1afb9c7b78ad5698524f4b08c6433ac33322d70a399736a5ce64c495f46d2078da2ffe928abe47e5a63ffe149136aa1f" +
        "171cb17905b9c1cffc6fbd28c05defd9"
    )
    val SIGNATURE_HEX: String = (
        "9b2ed6dcd315b48dea8a32fe21fee62da493612eb424fef85918a88249bdf67f7f6a7187a0ec12b195e3c60dfcd4c7ec" +
        "2c4c0509fe005c0aa1fe6fee1cc85f3a98a038aa54793d27422f87857000fd9a365a364f1d92e48abc121c8bd0826a9a" +
        "b5f52b49f54ca3d8e02b3d63a0276dbe4082abfd9838349681eca2ec85ed28523610eb9f18d70052eeac89d640d6f7a6" +
        "0e86bca9afac6c3ac9aa575d484100bac6e0492dfe3af2d9f20522464411dcf70f6ea9a042943908e60ec5a49d874cc8" +
        "aae29fa9e50e1556fb4e5917ea1d2d5c9ea61b148bfbd7c004b977a17776d6baded8c7c679d8b8c25eed8f421e5d2550" +
        "bdfdd741d2523202976a0764f01212f2"
    )

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
