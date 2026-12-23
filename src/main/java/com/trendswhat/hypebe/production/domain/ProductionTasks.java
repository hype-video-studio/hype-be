package com.trendswhat.hypebe.production.domain;

import java.util.Arrays;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;

import static com.trendswhat.hypebe.production.domain.Production.Phase.*;

/** Each cut and the soundtrack have independent, durable leases in the project snapshot. */
public final class ProductionTasks {
	public static final int MUSIC_TASK = 2;
	public static final class Task {
		public Production.Phase phase;
		public String error, lease, interactionId, ticket;
		public int polls, failures;
		public long due;

		public Task() {}
		Task(Production.Phase phase) { this.phase = phase; }

		long deadline() { return error == null && phase.automatic() ? due : Long.MAX_VALUE; }
	}

	public Task[] tasks = {new Task(VIDEO), new Task(VIDEO), new Task(SUGGEST)};

	public long deadline() {
		return Arrays.stream(tasks).mapToLong(Task::deadline).min().orElseThrow();
	}

	public int next() {
		long due = deadline();
		if (due == Long.MAX_VALUE) throw new IllegalStateException("No automatic task");
		for (int i = 0; i < tasks.length; i++) if (tasks[i].deadline() == due) return i;
		throw new IllegalStateException();
	}

	// Work on a detached snapshot. Only commit the claimed task's own outputs.
	public ProductionWork prepare(UUID id, long owner, Production p, int slot, boolean expired) {
		var task = tasks[slot];
		p.phase = task.phase;
		p.index = slot;
		p.error = null;
		p.interactionId = task.interactionId;
		p.ticket = task.ticket;
		p.downloadPolls = task.polls;
		p.downloadFailures = task.failures;
		return new ProductionWork(id, owner, p, task.lease, expired, slot);
	}

	public void merge(Production p, ProductionWork work) {
		var task = tasks[work.slot()];
		if (task.lease == null || !task.lease.equals(work.lease())) throw DomainException.conflict();
		var result = work.state();
		task.lease = null;
		task.phase = result.phase;
		task.error = result.error;
		task.ticket = result.ticket;
		task.interactionId = result.interactionId;
		task.polls = result.downloadPolls;
		task.failures = result.downloadFailures;
		task.due = result.nextAttempt();
		if (work.slot() == MUSIC_TASK) {
			p.music = result.music;
			p.score = result.score;
		}
		summarize(p);
	}

	public void command(Production p, Production.Command c) {
		var task = tasks[p.index];
		if (task.lease != null || !c.hasApproval()) throw new IllegalStateException();
		if ("retry".equals(c.action()) && task.error != null) {
			if (task.phase == VIDEO && c.message() != null) p.editCut(c.message());
			task.polls = task.failures = 0;
			task.error = null;
		} else if ("finish".equals(c.action()) && p.index == MUSIC_TASK && c.mode() != null &&
				(task.phase == MUSIC || (task.error != null && c.mode() == Studio.AudioMode.SILENT))) {
			p.selectMusic(c);
			task.phase = p.phase == MIX ? COMPLETE : SCORE;
			task.error = null;
		} else throw new IllegalStateException();
		task.due = 0;
		summarize(p);
	}

	// Expose a single actionable step to older clients, even if both cuts failed.
	public void summarize(Production p) {
		int selected = -1;
		for (int i = 0; i < tasks.length; i++) {
			if (tasks[i].error != null) { selected = i; break; }
			if (tasks[i].phase != COMPLETE && (selected < 0 || i == MUSIC_TASK)) selected = i;
		}
		p.index = selected < 0 ? 2 : selected;
		p.phase = selected < 0 ? MIX : tasks[selected].phase;
		p.error = selected < 0 ? null : tasks[selected].error;
		if (selected < 0) p.parallel = null;
	}
}
