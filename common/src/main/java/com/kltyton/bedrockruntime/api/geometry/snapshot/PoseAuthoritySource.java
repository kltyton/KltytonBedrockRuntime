package com.kltyton.bedrockruntime.api.geometry.snapshot;

/**
 * Origin of a model pose or OBB snapshot on the server.
 */
public enum PoseAuthoritySource {
    /** Computed directly on the server from Bedrock geometry, animations, graphs, and post-pose solvers. */
    SERVER_EVALUATED,
    /** Synchronized from a trusted client reporter (legacy / client-assisted fallback mode). */
    CLIENT_REPORTED
}
