package org.briarproject.briar.api.topic;

import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.bramble.api.sync.GroupId;
import org.briarproject.nullsafety.NotNullByDefault;

import javax.annotation.concurrent.Immutable;

/**
 * Rappresenta un Topic AJN indipendente dai Forum Briar associati.
 */
@Immutable
@NotNullByDefault
public class AJN_Topic {

	private final AJN_TopicId topicId;
	private final GroupId communityId;
	private final String name;
	private final String description;
	private final AuthorId creatorId;
	private final long createdAt;
	private final AJN_TopicStatus status;

	public AJN_Topic(AJN_TopicId topicId, GroupId communityId, String name,
			String description, AuthorId creatorId, long createdAt,
			AJN_TopicStatus status) {
		this.topicId = topicId;
		this.communityId = communityId;
		this.name = name;
		this.description = description;
		this.creatorId = creatorId;
		this.createdAt = createdAt;
		this.status = status;
	}

	public AJN_TopicId getTopicId() {
		return topicId;
	}

	public GroupId getCommunityId() {
		return communityId;
	}

	public String getName() {
		return name;
	}

	public String getDescription() {
		return description;
	}

	public AuthorId getCreatorId() {
		return creatorId;
	}

	public long getCreatedAt() {
		return createdAt;
	}

	public AJN_TopicStatus getStatus() {
		return status;
	}

	/** Ritorna true se il Topic è archiviato ed è in sola lettura */
	public boolean isReadOnly() {
		return status == AJN_TopicStatus.ARCHIVED;
	}

	/** Ritorna true se il Topic è attivo e può accettare nuovi post */
	public boolean canAcceptPosts() {
		return status == AJN_TopicStatus.ACTIVE;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		if (o == null || getClass() != o.getClass()) return false;
		AJN_Topic ajnTopic = (AJN_Topic) o;
		return topicId.equals(ajnTopic.topicId);
	}

	@Override
	public int hashCode() {
		return topicId.hashCode();
	}

	@Override
	public String toString() {
		return name;
	}
}