package org.briarproject.briar.api.identity;

import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.db.Transaction;
import org.briarproject.bramble.api.identity.Author;
import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.nullsafety.NotNullByDefault;

import javax.annotation.Nullable;

@NotNullByDefault
public interface AJN_UserIdentityManager {

	AJN_AppUserIdentity getUserIdentity(Author author) throws DbException;

	AJN_AppUserIdentity getUserIdentity(Transaction txn, Author author)
			throws DbException;

	void createLocalIdentityProfile(AuthorId authorId, AJN_ChannelProfile profile)
			throws DbException;

	void updateIdentityAttributes(AuthorId authorId,
			boolean verifiedInPerson, @Nullable byte[] communityPublicKey)
			throws DbException;
}
