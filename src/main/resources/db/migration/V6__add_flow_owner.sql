-- Flows created before ownership was recorded keep an unknown owner.
ALTER TABLE flow
    ADD COLUMN user_id BIGINT NULL,
    ADD CONSTRAINT fk_flow_user FOREIGN KEY (user_id) REFERENCES users (id);
