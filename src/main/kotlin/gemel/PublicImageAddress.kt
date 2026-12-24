package gemel

import java.net.InetAddress

private const val UNSIGNED_BYTE_MASK = 0xFF
private const val IPV4_BYTES = 4
private const val IPV6_BYTES = 16
private const val IPV4_FIRST_MULTICAST_OCTET = 224
private const val IPV4_PRIVATE_10 = 10
private const val IPV4_LOOPBACK = 127
private const val IPV4_CARRIER_GRADE = 100
private const val IPV4_LINK_LOCAL = 169
private const val IPV4_LINK_LOCAL_SECOND = 254
private const val IPV4_PRIVATE_172 = 172
private const val IPV4_SPECIAL_192 = 192
private const val IPV4_PRIVATE_192_SECOND = 168
private const val IPV4_6TO4_RELAY_SECOND = 88
private const val IPV4_6TO4_RELAY_THIRD = 99
private const val IPV4_SPECIAL_198 = 198
private const val IPV4_TEST_NET_2_SECOND = 51
private const val IPV4_TEST_NET_2_THIRD = 100
private const val IPV4_TEST_NET_3 = 203
private const val IPV4_TEST_NET_3_THIRD = 113
private const val IPV4_CARRIER_GRADE_SECOND_MIN = 64
private const val IPV4_CARRIER_GRADE_SECOND_MAX = 127
private const val IPV4_PRIVATE_172_SECOND_MIN = 16
private const val IPV4_PRIVATE_172_SECOND_MAX = 31
private const val IPV4_BENCHMARK_SECOND_MIN = 18
private const val IPV4_BENCHMARK_SECOND_MAX = 19
private const val IPV6_GLOBAL_FIRST_MIN = 0x20
private const val IPV6_GLOBAL_FIRST_MAX = 0x3F
private const val IPV6_DOCUMENTATION_SECOND_MIN = 0xF0
private const val IPV6_SPECIAL_FIRST = IPV6_GLOBAL_FIRST_MIN
private const val IPV6_DOCUMENTATION_FIRST = IPV6_GLOBAL_FIRST_MAX
private val carrierGradeSecondOctets = IPV4_CARRIER_GRADE_SECOND_MIN..IPV4_CARRIER_GRADE_SECOND_MAX
private val private172SecondOctets = IPV4_PRIVATE_172_SECOND_MIN..IPV4_PRIVATE_172_SECOND_MAX
private val benchmarkSecondOctets = IPV4_BENCHMARK_SECOND_MIN..IPV4_BENCHMARK_SECOND_MAX
private val ipv6GlobalFirstOctets = IPV6_GLOBAL_FIRST_MIN..IPV6_GLOBAL_FIRST_MAX
private val ipv6DocumentationSecondOctets = IPV6_DOCUMENTATION_SECOND_MIN..UNSIGNED_BYTE_MASK
private const val IPV6_2001_DOCUMENTATION_THIRD = 0x0D
private const val IPV6_2001_DOCUMENTATION_FOURTH = 0xB8
private const val THIRD_OCTET = 2
private const val FOURTH_OCTET = 3

internal fun isPublicImageAddress(address: InetAddress): Boolean =
    when {
        address.isAnyLocalAddress -> false
        address.isLoopbackAddress -> false
        address.isLinkLocalAddress -> false
        address.isSiteLocalAddress -> false
        address.isMulticastAddress -> false
        else -> {
            val octets = address.address
            when (octets.size) {
                IPV4_BYTES ->
                    isPublicIpv4(
                        octets[0].unsigned(),
                        octets[1].unsigned(),
                        octets[THIRD_OCTET].unsigned(),
                    )
                IPV6_BYTES -> isPublicIpv6(octets)
                else -> false
            }
        }
    }

private fun Byte.unsigned() = toInt() and UNSIGNED_BYTE_MASK

private fun isPublicIpv4(first: Int, second: Int, third: Int): Boolean =
    when (first) {
        0,
        IPV4_PRIVATE_10,
        IPV4_LOOPBACK,
        in IPV4_FIRST_MULTICAST_OCTET..UNSIGNED_BYTE_MASK -> false
        IPV4_CARRIER_GRADE -> second !in carrierGradeSecondOctets
        IPV4_LINK_LOCAL -> second != IPV4_LINK_LOCAL_SECOND
        IPV4_PRIVATE_172 -> second !in private172SecondOctets
        IPV4_SPECIAL_192 -> !isExcluded192(second, third)
        IPV4_SPECIAL_198 -> !(second in benchmarkSecondOctets || isTestNet2(second, third))
        IPV4_TEST_NET_3 -> !(second == 0 && third == IPV4_TEST_NET_3_THIRD)
        else -> true
    }

private fun isExcluded192(second: Int, third: Int): Boolean =
    when (second) {
        IPV4_PRIVATE_192_SECOND -> true
        0 -> third == 0 || third == 2
        IPV4_6TO4_RELAY_SECOND -> third == IPV4_6TO4_RELAY_THIRD
        else -> false
    }

private fun isTestNet2(second: Int, third: Int): Boolean =
    second == IPV4_TEST_NET_2_SECOND && third == IPV4_TEST_NET_2_THIRD

private fun isPublicIpv6(octets: ByteArray): Boolean {
    val first = octets[0].unsigned()
    val second = octets[1].unsigned()
    return when {
        first !in ipv6GlobalFirstOctets -> false
        first == IPV6_DOCUMENTATION_FIRST -> second !in ipv6DocumentationSecondOctets
        first != IPV6_SPECIAL_FIRST -> true
        second == 2 -> false
        second == 1 -> {
            val third = octets[THIRD_OCTET].unsigned()
            val fourth = octets[FOURTH_OCTET].unsigned()
            third >= 2 &&
                !(third == IPV6_2001_DOCUMENTATION_THIRD &&
                    fourth == IPV6_2001_DOCUMENTATION_FOURTH)
        }
        else -> true
    }
}

