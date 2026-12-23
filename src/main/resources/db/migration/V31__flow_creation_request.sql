-- NULL keys preserve unkeyed creates. The initial prompt can be edited after creation.
ALTER TABLE flow
    ADD COLUMN create_request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN create_prompt_hash BINARY(32) NULL,
    ADD UNIQUE KEY uq_flow_create_request (user_id, create_request_id);
