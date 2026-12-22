package com.nyx.nyxchat.domain.version.model

/** How strongly the mediator asks this build to update, strongest first. */
enum class UpdateLevel {
    /** Nothing newer is announced for this build. */
    NONE,

    /** A newer build is announced; the banner can be dismissed per version. */
    AVAILABLE,

    /** The mediator recommends a newer build as a security update; the banner cannot be dismissed. */
    URGENT,

    /** The mediator refuses this build's messages. */
    REQUIRED,
    ;

    companion object {
        /**
         * The level of [build] against the three thresholds of its platform, each `0` for none:
         * [min] is the oldest build the mediator takes, [recommended] the oldest it asks for as a
         * security update, [latest] the newest announced.
         */
        fun of(build: Long, min: Long, recommended: Long, latest: Long): UpdateLevel = when {
            min > build -> REQUIRED
            recommended > build -> URGENT
            latest > build -> AVAILABLE
            else -> NONE
        }
    }
}

/**
 * A newer build the mediator announces while it still takes this one.
 *
 * @property level [UpdateLevel.AVAILABLE] or [UpdateLevel.URGENT]
 * @property versionCode the newest build the mediator names
 */
data class SoftUpdate(val level: UpdateLevel, val versionCode: Long) {
    companion object {
        /** The soft update for [build], or null when the mediator announces none newer. */
        fun of(build: Long, recommended: Long, latest: Long): SoftUpdate? {
            val level = UpdateLevel.of(build, min = 0, recommended = recommended, latest = latest)
            return if (level == UpdateLevel.NONE) null else SoftUpdate(level, maxOf(recommended, latest))
        }
    }
}
