package com.kltyton.bedrockruntime.server.pose;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbEntityGeometrySnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbPartGeometrySnapshot;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Verifies pose, OBB geometry, and keyframe event parity between server-authoritative evaluation
 * and client-visual poses (K22).
 */
public final class ServerClientParityVerifier {
    public static final double DEFAULT_POSITION_TOLERANCE = 0.02;
    public static final double DEFAULT_ANGLE_TOLERANCE_DEG = 1.5;
    public static final double DEFAULT_EVENT_TIME_TOLERANCE_SEC = 0.06;

    private ServerClientParityVerifier() {
    }

    public static ParityReport compare(ModelPoseSnapshot serverSnapshot,
                                       ModelPoseSnapshot clientSnapshot,
                                       List<FiredEventSample> serverEvents,
                                       List<FiredEventSample> clientEvents) {
        return compare(serverSnapshot, clientSnapshot, serverEvents, clientEvents,
                DEFAULT_POSITION_TOLERANCE, DEFAULT_ANGLE_TOLERANCE_DEG, DEFAULT_EVENT_TIME_TOLERANCE_SEC);
    }

    public static ParityReport compare(ModelPoseSnapshot serverSnapshot,
                                       ModelPoseSnapshot clientSnapshot,
                                       List<FiredEventSample> serverEvents,
                                       List<FiredEventSample> clientEvents,
                                       double posToleranceBlocks,
                                       double angleToleranceDeg,
                                       double eventTimeToleranceSec) {
        Objects.requireNonNull(serverSnapshot, "serverSnapshot");
        Objects.requireNonNull(clientSnapshot, "clientSnapshot");

        Map<String, Matrix4f> srvBones = serverSnapshot.boneWorldMatrices();
        Map<String, Matrix4f> cliBones = clientSnapshot.boneWorldMatrices();

        List<String> missingOnClient = new ArrayList<>();
        List<String> missingOnServer = new ArrayList<>();
        List<BoneMismatch> mismatches = new ArrayList<>();
        double maxPosErr = 0.0;
        double maxAngleErr = 0.0;
        int checkedBones = 0;

        Vector3f posA = new Vector3f();
        Vector3f posB = new Vector3f();
        Quaternionf rotA = new Quaternionf();
        Quaternionf rotB = new Quaternionf();

        for (Map.Entry<String, Matrix4f> entry : srvBones.entrySet()) {
            String bone = entry.getKey();
            Matrix4f cliMat = cliBones.get(bone);
            if (cliMat == null) {
                missingOnClient.add(bone);
                continue;
            }
            checkedBones++;
            Matrix4f srvMat = entry.getValue();
            srvMat.getTranslation(posA);
            cliMat.getTranslation(posB);
            double posErr = posA.distance(posB);

            srvMat.getUnnormalizedRotation(rotA).normalize();
            cliMat.getUnnormalizedRotation(rotB).normalize();
            double dot = Math.abs(Math.max(-1.0, Math.min(1.0, rotA.dot(rotB))));
            double angleDeg = Math.toDegrees(2.0 * Math.acos(Math.min(1.0, dot)));

            if (posErr > maxPosErr) maxPosErr = posErr;
            if (angleDeg > maxAngleErr) maxAngleErr = angleDeg;
            if (posErr > posToleranceBlocks || angleDeg > angleToleranceDeg) {
                mismatches.add(new BoneMismatch(bone, posErr, angleDeg));
            }
        }
        for (String bone : cliBones.keySet()) {
            if (!srvBones.containsKey(bone)) {
                missingOnServer.add(bone);
            }
        }

        double maxObbCenterErr = 0.0;
        ObbEntityGeometrySnapshot srvObb = serverSnapshot.obbSnapshot().orElse(null);
        ObbEntityGeometrySnapshot cliObb = clientSnapshot.obbSnapshot().orElse(null);
        if (srvObb != null && cliObb != null) {
            for (ObbPartGeometrySnapshot sp : srvObb.parts()) {
                var cpOpt = cliObb.part(sp.key());
                if (cpOpt.isPresent()) {
                    double d = sp.geometry().worldCenter().distanceTo(cpOpt.get().geometry().worldCenter());
                    if (d > maxObbCenterErr) {
                        maxObbCenterErr = d;
                    }
                }
            }
        }

        double maxEventDrift = 0.0;
        int unmatchedEvents = 0;
        List<FiredEventSample> sEvents = serverEvents == null ? List.of() : serverEvents;
        List<FiredEventSample> cEvents = clientEvents == null ? List.of() : clientEvents;
        for (FiredEventSample se : sEvents) {
            double bestDrift = Double.POSITIVE_INFINITY;
            for (FiredEventSample ce : cEvents) {
                if (se.eventKey().equals(ce.eventKey())) {
                    double drift = Math.abs(se.timeSeconds() - ce.timeSeconds());
                    if (drift < bestDrift) {
                        bestDrift = drift;
                    }
                }
            }
            if (!Double.isFinite(bestDrift)) {
                unmatchedEvents++;
            } else if (bestDrift > maxEventDrift) {
                maxEventDrift = bestDrift;
            }
        }

        boolean ok = mismatches.isEmpty()
                && missingOnClient.isEmpty()
                && missingOnServer.isEmpty()
                && maxObbCenterErr <= posToleranceBlocks
                && unmatchedEvents == 0
                && maxEventDrift <= eventTimeToleranceSec;

        return new ParityReport(
                ok,
                checkedBones,
                maxPosErr,
                maxAngleErr,
                maxObbCenterErr,
                maxEventDrift,
                unmatchedEvents,
                List.copyOf(mismatches),
                List.copyOf(missingOnClient),
                List.copyOf(missingOnServer));
    }

    public record FiredEventSample(String eventKey, double timeSeconds) {
        public FiredEventSample {
            Objects.requireNonNull(eventKey, "eventKey");
        }
    }

    public record BoneMismatch(String boneName, double positionErrorBlocks, double angleErrorDegrees) {
    }

    public record ParityReport(
            boolean withinTolerance,
            int checkedBones,
            double maxPositionErrorBlocks,
            double maxAngleErrorDegrees,
            double maxObbCenterErrorBlocks,
            double maxEventTimeDriftSeconds,
            int unmatchedEvents,
            List<BoneMismatch> mismatchedBones,
            List<String> missingOnClient,
            List<String> missingOnServer) {
    }
}
