import type { AccountRecord, AccountStatus } from '../types/schema';

/**
 * The status an account returns to when its "Done" mark on the Migrate tab is undone. With
 * "Include still-following" the tab also lists accounts that were never unfollowed.
 */
export function statusBeforeDone(account: AccountRecord): AccountStatus {
  return account.unfollowedAt === undefined ? 'following' : 'unfollowed_migrate';
}
