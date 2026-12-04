package codewithmoise.org.blogbackend.services;

import codewithmoise.org.blogbackend.exception.PasswordResetException;
import codewithmoise.org.blogbackend.models.User;
import codewithmoise.org.blogbackend.repository.UserRepository;
import codewithmoise.org.blogbackend.util.OtpGenerator;
import codewithmoise.org.blogbackend.util.PasswordEncoder;
import codewithmoise.org.blogbackend.util.TokenGenerator;
import codewithmoise.org.blogbackend.util.ValidationUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Service
@RequiredArgsConstructor
@Slf4j
public class PasswordResetService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final OtpGenerator otpGenerator;

    @Value("${password.reset.otp.expiry.minutes:10}")
    private long otpExpiryMinutes;

    @Value("${password.reset.token.expiry.minutes:15}")
    private long resetTokenExpiryMinutes;

    @Value("${password.reset.request.cooldown.minutes:1}")
    private long resetRequestCooldownMinutes;

    @Value("${password.reset.max.attempts:5}")
    private int maxResetAttempts;

    @Value("${password.reset.lockout.hours:5}")
    private long lockoutDurationHours;

    // In-memory fallback tracking for unknown emails (so enumeration cannot bypass lockout)
    private final ConcurrentHashMap<String, FailureTracker> failureAttempts = new ConcurrentHashMap<>();

    private static class FailureTracker {
        AtomicInteger attempts = new AtomicInteger(0);
        volatile LocalDateTime lockedUntil = null;
    }

    /**
     * Request password reset for a user.
     * Generates a 6-digit OTP and sends reset email.
     * Always returns quietly or throws generic message on non-existent email to prevent enumeration.
     * @param email User email address
     */
    @Transactional
    public void requestPasswordReset(String email) {
        if (email == null || email.trim().isEmpty()) {
            throw new PasswordResetException("Email cannot be empty.");
        }

        email = ValidationUtil.sanitizeEmail(email);

        if (!ValidationUtil.isValidEmail(email)) {
            log.warn("Invalid email format attempted: {}", email);
            throw new PasswordResetException("Please provide a valid email address.");
        }

        if (ValidationUtil.containsSQLInjectionPatterns(email)) {
            log.warn("SQL injection pattern detected in email: {}", email);
            throw new PasswordResetException("Invalid email format.");
        }

        // Check if locked out (both in-memory and database level)
        checkBruteForceProtection(email);

        Optional<User> userOptional = userRepository.findByEmail(email);
        if (userOptional.isEmpty()) {
            recordFailedAttempt(email, null);
            log.warn("Password reset requested for non-existent email: {}", email);
            // Non-revealing exit
            return;
        }

        User user = userOptional.get();

        // Check user database-level lockout
        if (isUserLockedOut(user)) {
            log.warn("Account temporarily locked due to too many reset attempts: {}", email);
            throw new PasswordResetException("Too many failed attempts. This account is locked for " + lockoutDurationHours + " hours.");
        }

        // Rate limiting cooldown
        if (isResetRequestTooSoon(user)) {
            log.warn("Password reset requested too soon for user: {}", email);
            throw new PasswordResetException("Please wait before requesting another verification code.");
        }

        // Generate 6-digit numeric OTP
        String otp = otpGenerator.generateOtp();
        LocalDateTime otpExpiry = LocalDateTime.now().plusMinutes(otpExpiryMinutes);

        user.setOtp(otp);
        user.setOtpExpiryDate(otpExpiry);
        user.setPasswordResetRequested(true);
        user.setLastPasswordResetRequestTime(LocalDateTime.now());
        // Do not clear attempts or lock here; they clear only on successful verify/reset
        userRepository.save(user);

        // Send OTP email
        try {
            emailService.sendPasswordResetEmail(user.getEmail(), otp, user.getUsername() != null ? user.getUsername() : "User");
            log.info("Password reset OTP generated and sent to: {}", email);
        } catch (Exception e) {
            log.error("Failed to send password reset email to: {}", email, e);
            throw new PasswordResetException("Failed to send verification email. Please try again later.");
        }
    }

    /**
     * Verify the 6-digit OTP code or reset token.
     * Enforces the 5-trial attempt limit; on the 5th failure, locks the account for 5 hours.
     * On success, generates a short-lived reset token for setting the new password.
     * @param email User email (optional if token is provided)
     * @param tokenOrOtp 6-digit OTP or previously issued reset token
     * @return Generated reset token for the password update step
     */
    @Transactional
    public String verifyResetToken(String email, String tokenOrOtp) {
        if (tokenOrOtp == null || tokenOrOtp.trim().isEmpty()) {
            throw new PasswordResetException("Verification code is required.");
        }

        tokenOrOtp = tokenOrOtp.trim();

        // If email is provided, verify OTP against that user
        if (email != null && !email.trim().isEmpty()) {
            email = ValidationUtil.sanitizeEmail(email);
            checkBruteForceProtection(email);

            Optional<User> userOptional = userRepository.findByEmail(email);
            if (userOptional.isEmpty()) {
                recordFailedAttempt(email, null);
                throw new PasswordResetException("Invalid verification code.");
            }

            User user = userOptional.get();
            if (isUserLockedOut(user)) {
                throw new PasswordResetException("Too many failed attempts. This account is locked for " + lockoutDurationHours + " hours.");
            }

            // Check if OTP matches and is not expired
            if (user.getOtp() == null || !user.getOtp().equals(tokenOrOtp)) {
                int left = recordFailedAttempt(email, user);
                if (left <= 0) {
                    throw new PasswordResetException("You have reached the maximum 5 attempts. Email is blocked for " + lockoutDurationHours + " hours.");
                }
                throw new PasswordResetException("Invalid verification code. (" + left + (left == 1 ? " attempt" : " attempts") + " remaining)");
            }

            if (user.getOtpExpiryDate() == null || user.getOtpExpiryDate().isBefore(LocalDateTime.now())) {
                user.setOtp(null);
                user.setOtpExpiryDate(null);
                userRepository.save(user);
                throw new PasswordResetException("Verification code has expired. Please request a new one.");
            }

            // OTP verified successfully: issue a secure reset token
            String resetToken = TokenGenerator.generateSecureToken();
            LocalDateTime expiryTime = LocalDateTime.now().plusMinutes(resetTokenExpiryMinutes);

            user.setPasswordResetToken(resetToken);
            user.setPasswordResetTokenExpiryDate(expiryTime);
            // Clear OTP now that it's consumed
            user.setOtp(null);
            user.setOtpExpiryDate(null);
            // Reset failed attempts upon successful verification
            user.setPasswordResetFailedAttempts(0);
            user.setPasswordResetLockedUntil(null);
            userRepository.save(user);

            clearFailureTracker(email);
            log.info("OTP verified successfully for user: {}, issued reset token", email);
            return resetToken;
        }

        // Otherwise verify against passwordResetToken
        User user = userRepository.findByPasswordResetToken(tokenOrOtp)
                .orElseThrow(() -> new PasswordResetException("Invalid or expired reset token."));

        if (isUserLockedOut(user)) {
            throw new PasswordResetException("Too many failed attempts. This account is locked for " + lockoutDurationHours + " hours.");
        }

        if (user.getPasswordResetTokenExpiryDate() == null ||
                user.getPasswordResetTokenExpiryDate().isBefore(LocalDateTime.now())) {
            clearResetToken(user);
            throw new PasswordResetException("Reset token has expired. Please request a new one.");
        }

        return tokenOrOtp;
    }

    /**
     * Reset password with valid reset token or verified OTP.
     * @param token Reset token
     * @param newPassword New password
     * @param confirmPassword Confirm password
     */
    @Transactional
    public void resetPassword(String token, String newPassword, String confirmPassword) {
        if (token == null || token.trim().isEmpty()) {
            throw new PasswordResetException("Reset token is required.");
        }

        token = token.trim();

        if (newPassword == null || newPassword.isEmpty()) {
            throw new PasswordResetException("New password is required.");
        }

        if (confirmPassword == null || confirmPassword.isEmpty()) {
            throw new PasswordResetException("Password confirmation is required.");
        }

        if (!ValidationUtil.isValidLength(newPassword, 128)) {
            throw new PasswordResetException("Password is too long.");
        }

        // Validate password confirmation match
        if (!ValidationUtil.passwordsMatch(newPassword, confirmPassword)) {
            throw new PasswordResetException("Passwords do not match.");
        }

        // Validate password strength
        ValidationUtil.PasswordValidationResult validationResult = ValidationUtil.validatePassword(newPassword);
        if (!validationResult.isValid()) {
            throw new PasswordResetException(validationResult.getErrors());
        }

        // Find user by reset token or current otp
        String finalToken = token;
        User user = userRepository.findByPasswordResetToken(token)
                .or(() -> userRepository.findAll().stream().filter(u -> finalToken.equals(u.getOtp())).findFirst())
                .orElseThrow(() -> new PasswordResetException("Invalid or expired reset session."));

        if (isUserLockedOut(user)) {
            throw new PasswordResetException("Too many failed attempts. This account is locked for " + lockoutDurationHours + " hours.");
        }

        // Check if token expired
        if (user.getPasswordResetTokenExpiryDate() != null &&
                user.getPasswordResetTokenExpiryDate().isBefore(LocalDateTime.now())) {
            clearResetToken(user);
            throw new PasswordResetException("Reset token has expired. Please request a new one.");
        }

        // Ensure new password is different from current
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            throw new PasswordResetException("New password must be different from current password.");
        }

        // Update password
        user.setPassword(passwordEncoder.encode(newPassword));
        clearResetToken(user);
        user.setPasswordResetFailedAttempts(0);
        user.setPasswordResetLockedUntil(null);

        userRepository.save(user);

        if (user.getEmail() != null) {
            clearFailureTracker(user.getEmail());
        }

        log.info("Password successfully reset for user: {}", user.getEmail());
    }

    /**
     * Check if reset request is too soon (rate limiting)
     */
    private boolean isResetRequestTooSoon(User user) {
        if (user.getLastPasswordResetRequestTime() == null) {
            return false;
        }
        return user.getLastPasswordResetRequestTime()
                .plusMinutes(resetRequestCooldownMinutes)
                .isAfter(LocalDateTime.now());
    }

    /**
     * Clear reset token and OTP from user
     */
    @Transactional
    public void clearResetToken(User user) {
        user.setPasswordResetToken(null);
        user.setPasswordResetTokenExpiryDate(null);
        user.setPasswordResetRequested(false);
        user.setOtp(null);
        user.setOtpExpiryDate(null);
        userRepository.save(user);
    }

    /**
     * Check if user is locked out due to exceeding maximum attempts
     */
    private boolean isUserLockedOut(User user) {
        if (user.getPasswordResetLockedUntil() != null) {
            if (user.getPasswordResetLockedUntil().isAfter(LocalDateTime.now())) {
                return true;
            } else {
                // Lockout expired, reset attempts
                user.setPasswordResetLockedUntil(null);
                user.setPasswordResetFailedAttempts(0);
                userRepository.save(user);
            }
        }
        return false;
    }

    /**
     * Check brute force protection (in-memory tracking)
     */
    private void checkBruteForceProtection(String email) {
        FailureTracker tracker = failureAttempts.get(email);
        if (tracker != null && tracker.lockedUntil != null) {
            if (tracker.lockedUntil.isAfter(LocalDateTime.now())) {
                log.warn("Account temporarily locked due to too many reset attempts: {}", email);
                throw new PasswordResetException("Too many reset attempts. Account is locked for " + lockoutDurationHours + " hours.");
            } else {
                tracker.attempts.set(0);
                tracker.lockedUntil = null;
            }
        }
    }

    /**
     * Record a failed attempt on both user database record and in-memory tracker.
     * @return remaining attempts before lockout
     */
    private int recordFailedAttempt(String email, User user) {
        FailureTracker tracker = failureAttempts.computeIfAbsent(email, k -> new FailureTracker());
        int attempts = tracker.attempts.incrementAndGet();

        if (user != null) {
            int userAttempts = user.getPasswordResetFailedAttempts() + 1;
            user.setPasswordResetFailedAttempts(userAttempts);
            if (userAttempts >= maxResetAttempts) {
                LocalDateTime lockTime = LocalDateTime.now().plusHours(lockoutDurationHours);
                user.setPasswordResetLockedUntil(lockTime);
                tracker.lockedUntil = lockTime;
                log.warn("User {} locked out for {} hours after {} failed attempts", email, lockoutDurationHours, userAttempts);
            }
            userRepository.save(user);
            attempts = userAttempts;
        } else if (attempts >= maxResetAttempts) {
            tracker.lockedUntil = LocalDateTime.now().plusHours(lockoutDurationHours);
            log.warn("Email {} locked out for {} hours after {} failed attempts (unregistered/mock)", email, lockoutDurationHours, attempts);
        }

        return Math.max(0, maxResetAttempts - attempts);
    }

    private void clearFailureTracker(String email) {
        failureAttempts.remove(email);
    }
}
