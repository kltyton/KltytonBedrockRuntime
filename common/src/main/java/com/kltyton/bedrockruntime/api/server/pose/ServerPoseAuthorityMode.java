package com.kltyton.bedrockruntime.api.server.pose;

/**
 * Controls how an entity's bone pose and animation keyframes are evaluated on the server.
 */
public enum ServerPoseAuthorityMode {
    /** Evaluate skeleton poses, OBBs, and keyframes authoritatively on the server; ignore client reports. */
    SERVER_AUTHORITATIVE,
    /** Rely on trusted client-reported poses and keyframes (legacy mode). */
    CLIENT_ASSISTED,
    /** Use server authoritative evaluation whenever the entity's model asset is registered; otherwise fall back to client sync. */
    AUTO
}
