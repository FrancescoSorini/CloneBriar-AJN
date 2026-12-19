package org.briarproject.bramble.api.db;

import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.bramble.api.sync.GroupId;
import org.briarproject.nullsafety.NotNullByDefault;

import javax.annotation.concurrent.Immutable;

/**
 * Contenitore dati AJN Topic per persistenza nel database.
 */
@Immutable
@NotNullByDefault
public class AJN_TopicRecord {

	private final byte[] topicId;
	public final GroupId communityId;
	public final String name;
	public final String description;
	public final AuthorId creatorId;
	public final long createdAt;
	public final int status;

	public AJN_TopicRecord(byte[] topicId, GroupId communityId, String name,
			String description, AuthorId creatorId, long createdAt, int status) {
		this.topicId = topicId.clone();
		this.communityId = communityId;
		this.name = name;
		this.description = description;
		this.creatorId = creatorId;
		this.createdAt = createdAt;
		this.status = status;
	}

	public byte[] getTopicId() {
		return topicId.clone();
	}
}
