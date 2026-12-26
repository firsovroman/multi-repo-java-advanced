package com.paymentplatform.individuals.logging;

import com.paymentplatform.individuals.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

public final class LogContext {

    public static final String USER_UID = "userUid";
    public static final String ERROR_CODE = "errorCode";

    private static final String KEY = LogContext.class.getName();

    private volatile @Nullable UUID userUid;
    private volatile @Nullable String errorCode;

    private LogContext() {
    }

    public static LogContext attach(HttpServletRequest request) {
        LogContext logContext = new LogContext();
        request.setAttribute(KEY, logContext);
        return logContext;
    }

    public static void putUserUid(@Nullable UUID userUid) {
        if (userUid != null && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            LogContext logContext = (LogContext) attributes.getRequest().getAttribute(KEY);
            if (logContext != null) {
                logContext.userUid = userUid;
            }
        }
    }

    public static void putErrorCode(HttpServletRequest request, String errorCode) {
        LogContext logContext = (LogContext) request.getAttribute(KEY);
        if (logContext != null) {
            logContext.errorCode = errorCode;
        }
    }

    public static void putErrorCode(HttpServletRequest request, ErrorCode errorCode) {
        putErrorCode(request, errorCode.name());
    }

    public @Nullable UUID userUid() {
        return userUid;
    }

    public @Nullable String errorCode() {
        return errorCode;
    }
}
