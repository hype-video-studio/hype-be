package com.trendswhat.hypebe.editor.repository;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class EditRequestUsage {
	private final EditRequestUsageMapper db;

	EditRequestUsage(EditRequestUsageMapper db) { this.db = db; }

	// Commit before calling the provider. A timeout can still be a billable request.
	@Transactional
	public void reserve(long owner, UUID requestId) {
		try {
			db.reserve(owner, requestId.toString());
		} catch (DuplicateKeyException duplicate) {
			throw DomainException.conflict();
		}
	}
}
