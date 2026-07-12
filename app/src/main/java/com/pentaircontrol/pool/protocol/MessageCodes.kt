package com.pentaircontrol.pool.protocol

/**
 * ScreenLogic IP message codes (reverse-engineered community protocol).
 * Answers are typically QUERY + 1.
 *
 * Sources:
 * - https://github.com/dieselrabbit/screenlogicpy
 * - https://github.com/parnic/node-screenlogic
 * - https://github.com/ceisenach/screenlogic_over_ip
 */
object MessageCodes {
    const val ERROR_LOGIN_REJECTED = 13
    const val CHALLENGE_QUERY = 14
    const val CHALLENGE_ANSWER = 15
    const val PING_QUERY = 16
    const val PING_ANSWER = 17
    const val LOCALLOGIN_QUERY = 27
    const val LOCALLOGIN_ANSWER = 28
    const val ERROR_INVALID_REQUEST = 30
    const val ERROR_BAD_PARAMETER = 31

    const val FIRMWARE_QUERY = 8058
    const val GET_DATETIME_QUERY = 8110
    const val SET_DATETIME_QUERY = 8112
    const val VERSION_QUERY = 8120
    const val VERSION_ANSWER = 8121

    const val WEATHER_FORECAST_CHANGED = 9806
    const val WEATHER_FORECAST_QUERY = 9807

    const val STATUS_CHANGED = 12500
    const val COLOR_UPDATE = 12504
    const val CHEMISTRY_CHANGED = 12505
    const val ADD_CLIENT_QUERY = 12522
    const val REMOVE_CLIENT_QUERY = 12524
    const val POOLSTATUS_QUERY = 12526
    const val POOLSTATUS_ANSWER = 12527
    const val SETHEATTEMP_QUERY = 12528
    const val BUTTONPRESS_QUERY = 12530
    const val CTRLCONFIG_QUERY = 12532
    const val CTRLCONFIG_ANSWER = 12533
    const val SETHEATMODE_QUERY = 12538
    const val LIGHTCOMMAND_QUERY = 12556
    const val EQUIPMENT_QUERY = 12566
    const val SCGCONFIG_QUERY = 12572
    const val SETSCG_QUERY = 12576
    const val PUMPSTATUS_QUERY = 12584
    const val SETCOOLTEMP_QUERY = 12590
    const val CHEMISTRY_QUERY = 12592
    const val SETCHEMDATA_QUERY = 12594
    const val GATEWAYDATA_QUERY = 18003
    const val GATEWAYDATA_ANSWER = 18004

    /** UDP discovery broadcast port used by ScreenLogic gateways. */
    const val DISCOVERY_PORT = 1444

    /** Default TCP port on many ScreenLogic adapters. */
    const val DEFAULT_TCP_PORT = 80

    /** Pentair remote dispatcher for away-from-home login. */
    const val REMOTE_DISPATCHER_HOST = "screenlogicserver.pentair.com"
    const val REMOTE_DISPATCHER_PORT = 500
}
