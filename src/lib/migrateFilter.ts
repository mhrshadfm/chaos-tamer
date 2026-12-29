import type { AccountRecord } from '../types/schema';

export function isMigratedDone(acc: AccountRecord): boolean {
  return acc.status === 'migrated_following' || acc.status === 'migrated_requested';
}

/**
 * Whether an account belongs in "Ready to Follow". An account in the unfollow queue is still
 * followed, so "Include still-following" covers it too.
 */
export function isReadyToMigrate(acc: AccountRecord, includeFollowing: boolean): boolean {
  if (acc.status === 'unfollowed_migrate') return true;
  return (
    includeFollowing &&
    acc.intent === 'migrate' &&
    (acc.status === 'following' || acc.status === 'queued_unfollow')
  );
}
