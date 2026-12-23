package com.trendswhat.hypebe.generation.repository;

import java.time.LocalDate;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VideoQuotaMapper {

	record ReadRow(boolean isAdmin, LocalDate videoCompletedOn, String pending) {}

	@Select("""
			<script>
			SELECT is_admin, video_completed_on,
			       IF(video_lease_until &lt;= UTC_TIMESTAMP(6), NULL, pending_video) AS pending
			FROM users WHERE id = #{owner}
			<if test="lock"> FOR UPDATE</if>
			</script>
			""")
	ReadRow read(long owner, boolean lock);

	@Update("""
			UPDATE users SET pending_video = #{token},
			 video_lease_until = IF(#{transientRender}, TIMESTAMPADD(HOUR, 6, UTC_TIMESTAMP(6)), NULL)
			WHERE id = #{owner} AND is_admin = 0
			""")
	int reserve(String token, boolean transientRender, long owner);

	@Update("""
			UPDATE users SET pending_video = NULL, video_lease_until = NULL WHERE id = #{owner} AND pending_video = #{token}
			""")
	int release(long owner, String token);

	@Update("""
			UPDATE users SET video_completed_on = #{today}, pending_video = NULL, video_lease_until = NULL
			WHERE id = #{owner} AND is_admin = 0
			""")
	int complete(LocalDate today, long owner);
}
