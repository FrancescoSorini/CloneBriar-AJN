package org.briarproject.briar.identity;

import org.briarproject.bramble.api.db.DatabaseComponent;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.db.Transaction;
import org.briarproject.bramble.api.identity.Author;
import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.lifecycle.LifecycleManager;
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState;
import org.briarproject.bramble.api.lifecycle.LifecycleManager.OpenDatabaseHook;
import org.briarproject.briar.api.identity.AJN_AppUserIdentity;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.briarproject.briar.api.identity.AJN_UserIdentityManager;
import org.briarproject.nullsafety.NotNullByDefault;

import javax.annotation.Nullable;
import javax.annotation.concurrent.ThreadSafe;
import javax.inject.Inject;

@ThreadSafe
@NotNullByDefault
public class AJN_UserIdentityManagerImpl
		implements AJN_UserIdentityManager, OpenDatabaseHook {

	private final DatabaseComponent db;
	private final IdentityManager identityManager;
	private final LifecycleManager lifecycleManager;
	@Nullable
	private PendingLocalProfile pendingLocalProfile;

	@Inject
	public AJN_UserIdentityManagerImpl(DatabaseComponent db,
			IdentityManager identityManager,
			LifecycleManager lifecycleManager) {
		this.db = db;
		this.identityManager = identityManager;
		this.lifecycleManager = lifecycleManager;
	}

	@Override
	public AJN_AppUserIdentity getUserIdentity(Author author) throws DbException {
		return db.transactionWithResult(true,
				txn -> getUserIdentity(txn, author));
	}

	@Override
	public AJN_AppUserIdentity getUserIdentity(Transaction txn, Author author)
			throws DbException {
		AuthorId authorId = author.getId();
		AJN_ChannelProfile profile = parseChannelProfile(
				db.getChannelProfile(txn, authorId));
		boolean verifiedInPerson = db.isVerifiedInPerson(txn, authorId);
		byte[] communityPublicKey =
				db.getCommunityPublicKey(txn, authorId);
		return new AJN_AppUserIdentity(author, profile, verifiedInPerson,
				communityPublicKey);
	}

	@Override
	public synchronized void createLocalIdentityProfile(AuthorId authorId,
			AJN_ChannelProfile profile) throws DbException {
		AuthorId localAuthorId = identityManager.getLocalAuthor().getId();
		if (!localAuthorId.equals(authorId))
			throw new IllegalArgumentException(
					"Only the local identity profile can be selected");
		if (lifecycleManager.getLifecycleState() == LifecycleState.CREATED) {
			if (pendingLocalProfile != null &&
					(!authorId.equals(pendingLocalProfile.authorId) ||
							profile != pendingLocalProfile.profile)) {
				throw new IllegalStateException(
						"The local channel profile has already been selected");
			}
			pendingLocalProfile = new PendingLocalProfile(authorId, profile);
			return;
		}
		db.transaction(false, txn -> db.createUserProfileIdentity(txn,
				authorId, profile.name()));
	}

	@Override
	public synchronized void onDatabaseOpened(Transaction txn)
			throws DbException {
		PendingLocalProfile pending = pendingLocalProfile;
		if (pending == null) return;
		db.createUserProfileIdentity(txn, pending.authorId,
				pending.profile.name());
		pendingLocalProfile = null;
	}

	@Override
	public void updateIdentityAttributes(AuthorId authorId,
			boolean verifiedInPerson, @Nullable byte[] communityPublicKey)
			throws DbException {
		db.transaction(false, txn -> {
			AJN_ChannelProfile profile = parseChannelProfile(
					db.getChannelProfile(txn, authorId));
			if ((profile == AJN_ChannelProfile.EMERGENCY_A &&
					communityPublicKey != null) ||
					(profile == AJN_ChannelProfile.CENSORSHIP_B &&
							verifiedInPerson)) {
				throw new IllegalArgumentException(
						"Identity attributes do not match channel profile");
			}
			db.updateUserIdentityAttributes(txn, authorId,
					verifiedInPerson, communityPublicKey);
		});
	}

	private AJN_ChannelProfile parseChannelProfile(String value) {
		try {
			return AJN_ChannelProfile.valueOf(value);
		} catch (IllegalArgumentException e) {
			throw new IllegalStateException(
					"Unknown stored channel profile: " + value, e);
		}
	}

	private static class PendingLocalProfile {

		private final AuthorId authorId;
		private final AJN_ChannelProfile profile;

		private PendingLocalProfile(AuthorId authorId,
				AJN_ChannelProfile profile) {
			this.authorId = authorId;
			this.profile = profile;
		}
	}
}
