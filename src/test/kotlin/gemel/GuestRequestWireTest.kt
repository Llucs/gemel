package gemel

import java.util.UUID

private const val REQUEST_SLOT_COUNT = 80
private const val REQUEST_UUID_SLOT = 59
private const val REQUEST_UUID_VERSION = 4

internal fun verifyGuestRequestWire(assertThat: (Boolean, String) -> Unit) {
    val expected = object {}.javaClass.getResourceAsStream("/guest-request-wire.jsonl")
        ?.bufferedReader(Charsets.UTF_8)?.use { it.readLines() }
        ?: error("Missing guest request wire fixture")
    val attachments = listOf(
        listOf(listOf("/local/one", 1), "label.txt"),
        listOf(listOf("/local/two", 1), "café.png"),
    )
    val actual = listOf(
        GuestRequestWire("en").build("Hello", Turn(), null, false, 0),
        GuestRequestWire("pt-BR").build("Continue: café ☕", Turn("c_local", "r_local", "rc_local", 8), null, true, 1),
        GuestRequestWire("en").build("Read files", Turn("", "r_ignored", "rc_ignored", 0), attachments, false, 2),
        GuestRequestWire("en-US").build("Line 1\nLine 2 <&>", Turn("c_local", "", "", 1000), null, true, 0),
    )
    assertThat(actual.size == expected.size, "guest wire fixture case count")
    actual.zip(expected).forEachIndexed { index, (wire, serialized) ->
        assertThat(wire.size == REQUEST_SLOT_COUNT, "guest wire case $index has all $REQUEST_SLOT_COUNT slots")
        val id = wire[REQUEST_UUID_SLOT] as? String ?: error("Missing guest request UUID")
        val uuid = UUID.fromString(id)
        assertThat(uuid.version() == REQUEST_UUID_VERSION && uuid.toString() == id, "guest wire case $index has a UUID")
        // Normalize only the random value, after checking the original slot and format.
        wire[REQUEST_UUID_SLOT] = "<random-request-uuid>"
        assertThat(json(wire) == serialized, "guest wire case $index matches the original bytes")
    }
}
