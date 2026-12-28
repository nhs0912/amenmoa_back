-- Keep reply threads on surviving topics without retaining the deleted author.
ALTER TABLE prayer_topic_comments MODIFY author_id BIGINT NULL;
