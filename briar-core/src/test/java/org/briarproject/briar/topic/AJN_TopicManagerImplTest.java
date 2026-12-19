package org.briarproject.briar.topic;

import org.briarproject.bramble.api.UniqueId;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.db.AJN_TopicForumRecord;
import org.briarproject.bramble.api.db.AJN_TopicRecord;
import org.briarproject.bramble.api.db.DatabaseComponent;
import org.briarproject.bramble.api.db.Transaction;
import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.bramble.api.sync.Group;
import org.briarproject.bramble.api.sync.GroupId;
import org.briarproject.bramble.test.BrambleMockTestCase;
import org.briarproject.bramble.test.DbExpectations;
import org.briarproject.briar.api.forum.Forum;
import org.briarproject.briar.api.forum.ForumFactory;
import org.briarproject.briar.api.forum.ForumManager;
import org.briarproject.briar.api.topic.AJN_Topic;
import org.briarproject.briar.api.topic.AJN_TopicId;
import org.briarproject.briar.api.topic.AJN_TopicStatus;
import org.jmock.Expectations;
import org.junit.Test;

import static org.briarproject.bramble.test.TestUtils.getLocalAuthor;
import static org.briarproject.bramble.test.TestUtils.getRandomId;
import static org.junit.Assert.assertEquals;

public class AJN_TopicManagerImplTest extends BrambleMockTestCase {

	private final DatabaseComponent db = context.mock(DatabaseComponent.class);
	private final ForumFactory forumFactory = context.mock(ForumFactory.class);
	private final ForumManager forumManager = context.mock(ForumManager.class);
	private final IdentityManager identityManager =
			context.mock(IdentityManager.class);
	private final CryptoComponent cryptoComponent =
			context.mock(CryptoComponent.class);

	private final AJN_TopicManagerImpl manager = new AJN_TopicManagerImpl(
			db, forumFactory, forumManager, identityManager, cryptoComponent
	);

	@Test
	public void testCreateTopicIsIndependentOfForum() throws Exception {
		Transaction txn = new Transaction(null, false);
		LocalAuthor localAuthor = getLocalAuthor();
		byte[] rawTopicId = getRandomId();
		GroupId communityId = new GroupId(getRandomId());
		AJN_TopicId topicId = new AJN_TopicId(rawTopicId);

		context.checking(new DbExpectations() {{
			oneOf(db).transactionWithResult(with(false), withDbCallable(txn));
			oneOf(identityManager).getLocalAuthor(txn);
			will(returnValue(localAuthor));
			oneOf(cryptoComponent).generateUniqueId();
			will(returnValue(new UniqueId(rawTopicId)));
			oneOf(db).addAjnTopic(with(txn), with(any(AJN_TopicRecord.class)));
		}});

		AJN_Topic topic = manager.createTopic(communityId, "Topic Test",
				"Descrizione");

		assertEquals(topicId, topic.getTopicId());
		assertEquals(communityId, topic.getCommunityId());
		assertEquals(localAuthor.getId(), topic.getCreatorId());
		assertEquals(AJN_TopicStatus.ACTIVE, topic.getStatus());
	}

	@Test
	public void testCreateForumForTopicAssociatesAndSubscribes() throws Exception {
		Transaction txn = new Transaction(null, false);
		AJN_TopicId topicId = new AJN_TopicId(getRandomId());
		GroupId communityId = new GroupId(getRandomId());
		AuthorId creatorId = new AuthorId(getRandomId());
		GroupId forumGroupId = new GroupId(getRandomId());
		Group group = new Group(forumGroupId, ForumManager.CLIENT_ID, 0,
				new byte[0]);
		Forum forum = new Forum(group, "Forum specifico", new byte[0]);
		AJN_TopicRecord record = new AJN_TopicRecord(topicId.getBytes(),
				communityId, "Topic", "Descrizione", creatorId,
				System.currentTimeMillis(), AJN_TopicStatus.ACTIVE.getCode());

		context.checking(new DbExpectations() {{
			oneOf(db).transactionWithResult(with(false), withDbCallable(txn));
			oneOf(db).getAjnTopic(txn, topicId.getBytes());
			will(returnValue(record));
			oneOf(forumFactory).createForum("Forum specifico");
			will(returnValue(forum));
			oneOf(forumManager).addForum(txn, forum);
			oneOf(db).addAjnTopicForum(with(txn),
					with(any(AJN_TopicForumRecord.class)));
			oneOf(db).setAjnTopicSubscription(txn, forumGroupId, 2);
		}});

		assertEquals(forum, manager.createForumForTopic(topicId,
				"Forum specifico"));
	}

	@Test
	public void testArchiveTopic() throws Exception {
		Transaction txn = new Transaction(null, false);
		AJN_TopicId topicId = new AJN_TopicId(getRandomId());

		context.checking(new DbExpectations() {{
			oneOf(db).transaction(with(false), withDbRunnable(txn));
			oneOf(db).updateAjnTopicStatus(txn, topicId.getBytes(),
					AJN_TopicStatus.ARCHIVED.getCode());
		}});

		manager.archiveTopic(topicId);
	}

	@Test(expected = IllegalStateException.class)
	public void testCannotCreateForumForArchivedTopic() throws Exception {
		Transaction txn = new Transaction(null, false);
		AJN_TopicId topicId = new AJN_TopicId(getRandomId());
		AJN_TopicRecord record = new AJN_TopicRecord(topicId.getBytes(),
				new GroupId(getRandomId()), "Topic", "Descrizione",
				new AuthorId(getRandomId()), System.currentTimeMillis(),
				AJN_TopicStatus.ARCHIVED.getCode());

		context.checking(new DbExpectations() {{
			oneOf(db).transactionWithResult(with(false), withDbCallable(txn));
			oneOf(db).getAjnTopic(txn, topicId.getBytes());
			will(returnValue(record));
		}});

		manager.createForumForTopic(topicId, "Forum");
	}

	@Test(expected = IllegalStateException.class)
	public void testAddTopicPostFailsIfTopicIsArchived() throws Exception {
		Transaction txn = new Transaction(null, false);
		GroupId forumGroupId = new GroupId(getRandomId());
		AJN_TopicRecord archivedRecord = new AJN_TopicRecord(
				getRandomId(), new GroupId(getRandomId()), "Topic Archiviato",
				"Descrizione", new AuthorId(getRandomId()),
				System.currentTimeMillis(), AJN_TopicStatus.ARCHIVED.getCode()
		);

		context.checking(new DbExpectations() {{
			oneOf(db).transactionWithResult(with(false), withDbCallable(txn));
			oneOf(db).getAjnTopicByForumId(txn, forumGroupId);
			will(returnValue(archivedRecord));
		}});

		manager.addTopicPost(forumGroupId, "Post non consentito", null);
	}
}
