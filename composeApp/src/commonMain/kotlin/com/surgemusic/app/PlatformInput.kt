package com.surgemusic.app

/**
 * True when the platform's primary pointer is a finger on a touchscreen (Android), false
 * for pointer-driven desktops (mouse/trackpad + keyboard). Drives the platform-dependent
 * minimum interactive target size (audit C4: Material's 48dp class on touch, the WCAG
 * 2.5.8 24px floor on denser desktops) and the phone type scale (audit C6).
 */
expect fun isTouchPlatform(): Boolean
