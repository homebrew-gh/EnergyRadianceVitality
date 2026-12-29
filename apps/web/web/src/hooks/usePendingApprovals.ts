import { useSyncExternalStore } from "react";
import { SERVER } from "../lib/backend";
import {
  pendingApprovalsSnapshot,
  subscribePendingApprovals,
  type PendingApprovals,
} from "../lib/server/approvals";

const NO_PENDING: PendingApprovals = { total: 0, workouts: 0, programs: 0, workoutTargetAppIds: [] };
const noopSubscribe = () => () => undefined;
const noopSnapshot = () => NO_PENDING;

function useServerPendingApprovals(): PendingApprovals {
  return useSyncExternalStore(subscribePendingApprovals, pendingApprovalsSnapshot);
}

function useNoPendingApprovals(): PendingApprovals {
  return useSyncExternalStore(noopSubscribe, noopSnapshot);
}

export const usePendingApprovals = SERVER ? useServerPendingApprovals : useNoPendingApprovals;
