package com.trendswhat.hypebe.auth.repository;

import java.util.Optional;

import com.trendswhat.hypebe.auth.domain.GuestAccount;
import com.trendswhat.hypebe.auth.domain.UserProfile;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserMapper {
	@Insert("""
			INSERT INTO users (google_sub, email) VALUES (#{subject}, #{email})
			ON DUPLICATE KEY UPDATE email = #{email}
			""")
	void recordLogin(String subject, String email);

	@Select("SELECT guest_number AS number, guest_password_hash AS passwordHash FROM users WHERE guest_number = #{number}")
	Optional<GuestAccount> guest(String number);

	@Select("SELECT id, email, is_admin FROM users WHERE guest_number = #{number}")
	Optional<UserProfile> byGuest(String number);

	@Select("SELECT id, email, is_admin FROM users WHERE google_sub = #{subject}")
	Optional<UserProfile> byGoogle(String subject);
}
