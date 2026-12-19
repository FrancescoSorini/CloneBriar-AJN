package org.briarproject.briar.api.topic;

import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.db.Transaction;
import org.briarproject.bramble.api.sync.ClientId;
import org.briarproject.bramble.api.sync.GroupId;
import org.briarproject.bramble.api.sync.MessageId;
import org.briarproject.briar.api.forum.Forum;
import org.briarproject.briar.api.forum.ForumPostHeader;
import org.briarproject.nullsafety.NotNullByDefault;

import java.util.Collection;

import javax.annotation.Nullable;

@NotNullByDefault
public interface AJN_TopicManager {

	/**
	 * Identificatore unico del client Topic per il sistema di Sync.
	 */
	ClientId CLIENT_ID = new ClientId("org.briarproject.briar.topic");

	/**
	 * Crea un Topic AJN senza creare un Forum Briar.
	 */
	AJN_Topic createTopic(GroupId communityId, String name, String description)
			throws DbException;

	/**
	 * Crea un Topic AJN all'interno di una transazione DB esistente.
	 */
	AJN_Topic createTopic(Transaction txn, GroupId communityId, String name,
			String description) throws DbException;

	/**
	 * Creates and subscribes to a Briar forum associated with the given topic.
	 */
	Forum createForumForTopic(AJN_TopicId topicId, String forumName)
			throws DbException;

	/**
	 * Creates and subscribes to a Briar forum within the given transaction.
	 */
	Forum createForumForTopic(Transaction txn, AJN_TopicId topicId,
			String forumName) throws DbException;

	/**
	 * Ritorna il Topic associato all'ID specificato.
	 */
	@Nullable
	AJN_Topic getTopic(AJN_TopicId topicId) throws DbException;

	/**
	 * Ritorna il Topic associato all'ID specificato all'interno di una transazione DB.
	 */
	@Nullable
	AJN_Topic getTopic(Transaction txn, AJN_TopicId topicId) throws DbException;

	/**
	 * Ritorna il Topic associato all'ID del Forum Briar nativo sottostante.
	 */
	@Nullable
	AJN_Topic getTopicByForumId(GroupId forumGroupId) throws DbException;

	/**
	 * Ritorna il Topic associato all'ID del Forum Briar nativo sottostante in una transazione.
	 */
	@Nullable
	AJN_Topic getTopicByForumId(Transaction txn, GroupId forumGroupId)
			throws DbException;

	/**
	 * Ritorna tutti i Topic registrati nel client.
	 */
	Collection<AJN_Topic> getTopics() throws DbException;

	/**
	 * Ritorna tutti i Topic registrati nel client all'interno di una transazione.
	 */
	Collection<AJN_Topic> getTopics(Transaction txn) throws DbException;

	/**
	 * Returns the Briar forums associated with the given topic.
	 */
	Collection<GroupId> getForumIds(AJN_TopicId topicId) throws DbException;

	/**
	 * Returns the Briar forums associated with the given topic in a transaction.
	 */
	Collection<GroupId> getForumIds(Transaction txn, AJN_TopicId topicId)
			throws DbException;

	/**
	 * Ritorna lo stato di iscrizione dell'utente locale per il Forum specificato.
	 */
	AJN_SubscriptionState getSubscriptionState(GroupId forumGroupId)
			throws DbException;

	/**
	 * Ritorna lo stato di iscrizione dell'utente locale al Forum nella transazione.
	 */
	AJN_SubscriptionState getSubscriptionState(Transaction txn,
			GroupId forumGroupId) throws DbException;

	/**
	 * Aggiorna lo stato di iscrizione dell'utente locale per il Forum specificato.
	 */
	void setSubscriptionState(GroupId forumGroupId, AJN_SubscriptionState state)
			throws DbException;

	/**
	 * Aggiorna lo stato di iscrizione dell'utente locale al Forum nella transazione.
	 */
	void setSubscriptionState(Transaction txn, GroupId forumGroupId,
			AJN_SubscriptionState state) throws DbException;

	/**
	 * Archivia un Topic rendendolo in sola lettura.
	 */
	void archiveTopic(AJN_TopicId topicId) throws DbException;

	/**
	 * Archivia un Topic all'interno di una transazione.
	 */
	void archiveTopic(Transaction txn, AJN_TopicId topicId) throws DbException;

	/**
	 * Pubblica un post nel Forum specificato se il Topic associato è attivo.
	 */
	ForumPostHeader addTopicPost(GroupId forumGroupId, String text,
			@Nullable MessageId parentId) throws DbException;

	/**
	 * Pubblica un post nel Forum specificato all'interno di una transazione.
	 */
	ForumPostHeader addTopicPost(Transaction txn, GroupId forumGroupId,
			String text, @Nullable MessageId parentId) throws DbException;
}
