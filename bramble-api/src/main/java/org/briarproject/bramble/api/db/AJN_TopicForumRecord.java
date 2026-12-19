package org.briarproject.bramble.api.db;

import org.briarproject.bramble.api.sync.GroupId;
import org.briarproject.nullsafety.NotNullByDefault;

import javax.annotation.concurrent.Immutable;

@Immutable
@NotNullByDefault
public class AJN_TopicForumRecord {

	private final byte[] topicId;
	public final GroupId forumGroupId;

	public AJN_TopicForumRecord(byte[] topicId, GroupId forumGroupId) {
		this.topicId = topicId.clone();
		this.forumGroupId = forumGroupId;
	}

	public byte[] getTopicId() {
		return topicId.clone();
	}
}
