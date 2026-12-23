package com.trendswhat.hypebe.production.repository;

import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ProductionMapper {

	record FindRow(String id, String production) {}

	record ClaimRow(String flowId, long userId, String production, String leaseToken) {}

	@Select("""
			SELECT f.id, s.production FROM flow f LEFT JOIN flow_studio s ON s.flow_id=f.id
			WHERE f.id=#{id} AND f.user_id=#{owner} AND f.deleted_at IS NULL
			""")
	Optional<FindRow> find(String id, long owner);

	@Insert("""
			INSERT INTO flow_studio(flow_id,status,selection,script_provider,production,production_due)
			VALUES (#{id}, 'REVIEW', #{selection}, 'promo', #{production}, CURRENT_TIMESTAMP(6))
			""")
	int insert(String id, String selection, String production);

	@Select("""
			SELECT s.flow_id, f.user_id, s.production, s.lease_token FROM flow_studio s JOIN flow f ON f.id=s.flow_id
			WHERE s.status='REVIEW' AND s.script_provider='promo' AND s.production IS NOT NULL AND f.deleted_at IS NULL
			  AND s.production_due <= CURRENT_TIMESTAMP(6) AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
			ORDER BY s.production_due LIMIT 1 FOR UPDATE SKIP LOCKED
			""")
	Optional<ClaimRow> claim();

	@Update("""
			UPDATE flow_studio SET lease_token=#{lease},lease_until=TIMESTAMPADD(MINUTE, 8, CURRENT_TIMESTAMP(6))
			WHERE flow_id=#{id}
			""")
	int acquireLease(String lease, String id);

	@Select("""
			SELECT id FROM flow WHERE id=#{id} AND deleted_at IS NULL FOR UPDATE
			""")
	Optional<String> lockFlow(String id);

	@Select("""
			SELECT production FROM flow_studio WHERE flow_id=#{id} FOR UPDATE
			""")
	Optional<String> lockProduction(String id);

	@Update("""
			UPDATE flow_studio SET status='COMPLETE',script=#{script} WHERE flow_id=#{id}
			""")
	int finish(String script, String id);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id=s.flow_id
			SET s.production=#{snapshot}, s.lease_token=NULL, s.lease_until=NULL,
				s.production_due=IF(#{queued},TIMESTAMPADD(MICROSECOND, #{delay}, CURRENT_TIMESTAMP(6)), NULL)
			WHERE s.flow_id=#{id} AND s.status='REVIEW' AND f.deleted_at IS NULL
			  AND s.lease_token <=> #{lease} AND s.production->>'$.revision'=#{previous}
			""")
	int write(String snapshot, boolean queued, String id, long delay, String lease, String previous);
}
