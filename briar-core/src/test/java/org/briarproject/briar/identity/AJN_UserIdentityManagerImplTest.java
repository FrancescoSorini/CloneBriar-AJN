package org.briarproject.briar.identity;

import org.briarproject.bramble.api.db.DatabaseComponent;
import org.briarproject.bramble.api.db.Transaction;
import org.briarproject.bramble.api.identity.Author;
import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.bramble.api.lifecycle.LifecycleManager;
import org.briarproject.bramble.test.BrambleMockTestCase;
import org.briarproject.bramble.test.DbExpectations;
import org.briarproject.briar.api.identity.AJN_AppUserIdentity;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.junit.Test;

import static org.briarproject.bramble.test.TestUtils.getAuthor;
import static org.briarproject.bramble.test.TestUtils.getLocalAuthor;
import static org.junit.Assert.assertEquals;

public class AJN_UserIdentityManagerImplTest extends BrambleMockTestCase {

	private final DatabaseComponent db = context.mock(DatabaseComponent.class);
	private final IdentityManager identityManager =
			context.mock(IdentityManager.class);
	private final LifecycleManager lifecycleManager =
			context.mock(LifecycleManager.class);
	private final AJN_UserIdentityManagerImpl manager =
			new AJN_UserIdentityManagerImpl(db, identityManager, lifecycleManager);

	@Test
	public void testLoadsUserIdentity() throws Exception {
		Author author = getAuthor();
		Transaction txn = new Transaction(null, true);
		context.checking(new DbExpectations() {{
			oneOf(db).transactionWithResult(with(true), withDbCallable(txn));
			oneOf(db).getChannelProfile(txn, author.getId());
			will(returnValue(AJN_ChannelProfile.CENSORSHIP_B.name()));
			oneOf(db).isVerifiedInPerson(txn, author.getId());
			will(returnValue(false));
			oneOf(db).getCommunityPublicKey(txn, author.getId());
			will(returnValue(null));
		}});

		AJN_AppUserIdentity result = manager.getUserIdentity(author);
		assertEquals(author.getId(), result.getId());
		assertEquals(AJN_ChannelProfile.CENSORSHIP_B, result.getChannelProfile());
	}

	@Test
	public void testCreatesLocalProfileOnce() throws Exception {
		LocalAuthor author = getLocalAuthor();
		AuthorId authorId = author.getId();
		context.checking(new DbExpectations() {{
			oneOf(identityManager).getLocalAuthor();
			will(returnValue(author));
			oneOf(lifecycleManager).getLifecycleState();
			will(returnValue(LifecycleManager.LifecycleState.CREATED));
			oneOf(db).createUserProfileIdentity(
					with(any(Transaction.class)), with(authorId),
					with(AJN_ChannelProfile.CENSORSHIP_B.name()));
		}});

		manager.createLocalIdentityProfile(authorId,
				AJN_ChannelProfile.CENSORSHIP_B);
		manager.onDatabaseOpened(new Transaction(null, false));
	}
}
