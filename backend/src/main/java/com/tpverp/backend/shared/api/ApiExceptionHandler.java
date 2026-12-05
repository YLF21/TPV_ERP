package com.tpverp.backend.shared.api;

import com.tpverp.backend.catalog.ProductClassificationVersionConflictException;
import com.tpverp.backend.audit.AuditResult;
import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.licensing.application.LicenseValidationException;
import com.tpverp.backend.document.CustomerCreditLimitExceededException;
import com.tpverp.backend.document.FiscalQrUnavailableException;
import com.tpverp.backend.document.GenericSaleConfirmationBlockedException;
import com.tpverp.backend.document.PaymentSessionClosedException;
import com.tpverp.backend.document.RefundTenderOverrideRequiredException;
import com.tpverp.backend.document.TicketHasPreviousReturnsException;
import com.tpverp.backend.document.TicketAlreadyInvoicedException;
import com.tpverp.backend.document.TicketGeneratedVoucherAlreadyUsedException;
import com.tpverp.backend.document.TicketNotFoundException;
import com.tpverp.backend.document.template.DocumentTemplateRequiredException;
import com.tpverp.backend.security.application.AuthenticationFailedException;
import com.tpverp.backend.security.application.OperationalAuthorizationCredentialsException;
import com.tpverp.backend.security.application.TerminalDisabledException;
import com.tpverp.backend.security.application.RoleInUseException;
import com.tpverp.backend.security.domain.UserAccount;
import com.tpverp.backend.security.gestion.GestionGroupInvalidPasswordException;
import com.tpverp.backend.security.gestion.GestionGroupLockedException;
import com.tpverp.backend.security.gestion.GestionGroupUnlockThrottledException;
import com.tpverp.backend.security.sales.SaleOperationAuthorizationDeniedException;
import com.tpverp.backend.security.sales.SaleOperationAuthorizationThrottledException;
import com.tpverp.backend.terminal.PaymentTerminalApiException;
import com.tpverp.backend.inventory.WarehouseConfirmationException;
import com.tpverp.backend.inventory.WarehouseInputService.WarehouseExcelImportSnapshotException;
import com.tpverp.backend.management.SafeManagementRetirementService.SafeRetirementStaleStateException;
import com.tpverp.backend.management.SafeManagementRetirementService.ProtectedSystemProductException;
import com.tpverp.backend.party.loyalty.central.MemberBalanceCentralException;
import com.tpverp.backend.party.loyalty.central.MemberBalanceReservationConflictException;
import com.tpverp.backend.party.MemberBalanceOfficialSyncRequiredException;
import com.tpverp.backend.verifactu.VerifactuCertificateApiException;
import com.tpverp.backend.verifactu.FiscalProductCapabilityViolationException;
import com.tpverp.backend.verifactu.FiscalCorrectionIdempotencyConflictException;
import com.tpverp.backend.verifactu.FiscalCorrectionPendingConflictException;
import com.tpverp.backend.shared.i18n.LocalizedMessages;
import com.tpverp.backend.shared.i18n.RequiredField;
import com.tpverp.backend.shared.i18n.SupportedLanguage;
import com.tpverp.backend.shared.i18n.SystemErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Arrays;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.springframework.context.MessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(org.springframework.mail.MailAuthenticationException.class)
    ProblemDetail mailAuthentication(org.springframework.mail.MailAuthenticationException exception,
            HttpServletRequest request) {
        var language = language(request);
        // Never expose SMTP replies: they may contain account identifiers or credentials.
        String code = "message.smtp.authentication_failed";
        return problem(HttpStatus.BAD_GATEWAY, code,
                localizedExceptionDetail(code, SystemErrorCode.STATE_CONFLICT, language), language, request);
    }

    @ExceptionHandler(com.tpverp.backend.terminal.TerminalLinkingException.class)
    ProblemDetail terminalLinking(com.tpverp.backend.terminal.TerminalLinkingException exception) {
        var problem = ProblemDetail.forStatusAndDetail(exception.status(), exception.getMessage());
        problem.setProperty("code", exception.getMessage());
        problem.setType(URI.create("urn:tpv-erp:error:" + exception.getMessage()));
        return problem;
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private final LocalizedMessages messages;
    private final AuditService audit;

    public ApiExceptionHandler(MessageSource messageSource) {
        this(messageSource, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ApiExceptionHandler(MessageSource messageSource, @Nullable AuditService audit) {
        this.messages = new LocalizedMessages(messageSource);
        this.audit = audit;
    }

    @ExceptionHandler({FiscalCorrectionIdempotencyConflictException.class,
            FiscalCorrectionPendingConflictException.class})
    ProblemDetail fiscalCorrectionConflict(RuntimeException exception, HttpServletRequest request) {
        var language = language(request);
        boolean idempotency = exception instanceof FiscalCorrectionIdempotencyConflictException;
        String code = idempotency
                ? FiscalCorrectionIdempotencyConflictException.CODE
                : FiscalCorrectionPendingConflictException.CODE;
        String detail = switch (language) {
            case EN -> idempotency
                    ? "The idempotency key was already used with a different correction payload."
                    : "Another correction for this record is still pending.";
            case ZH -> idempotency
                    ? "此幂等键已用于不同的更正内容。"
                    : "此记录已有待处理的更正。";
            default -> idempotency
                    ? "La clave idempotente ya se usó con otro contenido de subsanación."
                    : "Ya existe una subsanación pendiente para este registro.";
        };
        return problem(HttpStatus.CONFLICT, code, detail, language, request);
    }

    /** Compatibility helper for direct callers that explicitly handle Excel. */
    public ResponseEntity<java.util.Map<String, Object>> uploadTooLarge(MaxUploadSizeExceededException exception) {
        return excelUploadTooLarge(SupportedLanguage.ES);
    }

    /** Handles multipart rejection before a controller method is selected. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> uploadTooLarge(
            MaxUploadSizeExceededException exception,
            HttpServletRequest request) {
        if (request == null || request.getRequestURI() == null
                || !request.getRequestURI().startsWith("/api/v1/product-excel-imports")) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(problem(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE",
                            payloadTooLargeText(language(request)), language(request), request));
        }
        return excelUploadTooLarge(language(request));
    }

    private ResponseEntity<java.util.Map<String, Object>> excelUploadTooLarge(SupportedLanguage language) {
        if (audit != null) {
            try {
                audit.record("PRODUCT_EXCEL_IMPORT_READ", AuditResult.FALLO,
                        java.util.Map.of("fileName", "", "sha256", "", "code", "FILE_TOO_LARGE"));
            } catch (RuntimeException ignored) {
                // Transport-level audit is best-effort and cannot hide the 413.
            }
        }
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("code", "FILE_TOO_LARGE");
        body.put("message", switch (language) {
            case EN -> "The workbook exceeds 10 MB";
            case ZH -> "工作簿超过 10 MB";
            default -> "El fichero supera 10 MB";
        });
        body.put("attribute", "file");
        body.put("receivedValue", null);
        body.put("reason", switch (language) {
            case EN -> "The workbook exceeds the permitted size limit";
            case ZH -> "工作簿超过允许的大小限制";
            default -> "El fichero supera el límite de tamaño permitido";
        });
        body.put("acceptedValues", "<= 10 MB");
        body.put("recommendedFix", switch (language) {
            case EN -> "Split the workbook or reduce its size";
            case ZH -> "拆分工作簿或减小其大小";
            default -> "Divide el fichero o reduce su tamaño";
        });
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(body);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<?> accessDenied(
            AccessDeniedException exception,
            HttpServletRequest request) {
        boolean excelEndpoint = request != null && request.getRequestURI() != null
                && request.getRequestURI().startsWith("/api/v1/product-excel-imports");
        if (!excelEndpoint) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(problem(HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                            permissionDeniedText(language(request)), language(request), request));
        }
        if (audit != null) {
            try {
                audit.record(excelPermissionAuditEvent(request), AuditResult.FALLO,
                        java.util.Map.of("code", "PERMISSION_DENIED"));
            } catch (RuntimeException ignored) {
                // Authorization auditing is best-effort and cannot hide the 403.
            }
        }
        SupportedLanguage currentLanguage = language(request);
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("code", "PERMISSION_DENIED");
        body.put("message", permissionDeniedText(currentLanguage));
        body.put("attribute", "context");
        body.put("receivedValue", request.getRequestURI());
        body.put("reason", switch (currentLanguage) {
            case EN -> "The permission does not match the import context";
            case ZH -> "权限与导入上下文不匹配";
            default -> "El permiso no corresponde al contexto de la importación";
        });
        body.put("acceptedValues", switch (currentLanguage) {
            case EN -> "STOCK: GESTION_PRODUCTO; WAREHOUSE_INPUT/OUTPUT read: GESTION_ALMACEN; master or supplier changes: both";
            case ZH -> "STOCK：GESTION_PRODUCTO；WAREHOUSE_INPUT/OUTPUT读取：GESTION_ALMACEN；主数据或供应商变更：两者都需要";
            default -> "STOCK: GESTION_PRODUCTO; lectura WAREHOUSE_INPUT/OUTPUT: GESTION_ALMACEN; cambios maestros o proveedor: ambos";
        });
        body.put("recommendedFix", switch (currentLanguage) {
            case EN -> "Request the permission required for this context";
            case ZH -> "申请此上下文所需的权限";
            default -> "Solicita el permiso requerido para este contexto";
        });
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
    }

    private static String permissionDeniedText(SupportedLanguage language) {
        return switch (language) {
            case EN -> "You do not have permission for this operation";
            case ZH -> "没有执行此操作的权限";
            default -> "No tienes permiso para esta operación";
        };
    }

    private static String payloadTooLargeText(SupportedLanguage language) {
        return switch (language) {
            case EN -> "The request body exceeds the permitted limit";
            case ZH -> "请求正文超过允许的大小限制";
            default -> "El cuerpo supera el límite permitido";
        };
    }

    private static String excelPermissionAuditEvent(HttpServletRequest request) {
        String uri = request == null ? "" : request.getRequestURI();
        int marker = uri.indexOf("/api/v1/product-excel-imports/");
        String operation = marker < 0 ? "UNKNOWN"
                : uri.substring(marker + "/api/v1/product-excel-imports/".length())
                        .replaceAll("[^A-Za-z0-9].*", "").toUpperCase(java.util.Locale.ROOT);
        return "PRODUCT_EXCEL_IMPORT_" + (operation.isBlank() ? "ACCESS" : operation);
    }

    @ExceptionHandler(com.tpverp.backend.party.CustomerIdentityException.class)
    ProblemDetail customerIdentityProblem(com.tpverp.backend.party.CustomerIdentityException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(exception.status(), exception.code(), customerAddressDetail(exception.code(), language), language, request);
    }

    private static String customerAddressDetail(String code, SupportedLanguage language) {
        String[] text = switch (code) {
            case "CUSTOMER_ADDRESSES_VERSION_CONFLICT" -> new String[] {"El cliente ha cambiado. Recarga antes de modificar sus direcciones.", "The customer has changed. Reload before editing addresses.", "客户资料已更改。请刷新后再编辑地址。"};
            case "CUSTOMER_ADDRESSES_PENDING" -> new String[] {"Las direcciones tienen cambios pendientes de sincronizar.", "Address changes are awaiting synchronization.", "地址更改正在等待同步。"};
            case "CUSTOMER_ADDRESSES_CONFLICT" -> new String[] {"Otra tienda ha cambiado las direcciones. Revisa los cambios antes de continuar.", "Another store changed these addresses. Review the changes before continuing.", "另一门店已更改地址。请先核对更改。"};
            case "CUSTOMER_ADDRESSES_REFRESH_REQUIRED" -> new String[] {"Actualiza las direcciones desde el servidor central antes de modificarlas.", "Refresh the addresses from the central server before editing them.", "请先从中央服务器刷新地址再编辑。"};
            case "CUSTOMER_ADDRESSES_INVALID" -> new String[] {"Revisa las direcciones: los datos o su tamaño no son válidos.", "Check the addresses: their data or size is invalid.", "请检查地址：数据或长度无效。"};
            default -> null;
        };
        return text == null ? code : text[language == SupportedLanguage.EN ? 1 : language == SupportedLanguage.ZH ? 2 : 0];
    }

    @ExceptionHandler(PaymentTerminalApiException.class)
    ProblemDetail paymentTerminalProblem(PaymentTerminalApiException exception, HttpServletRequest request) {
        return problem(exception.status(), exception.code(), exception.getMessage(), language(request), request);
    }

    @ExceptionHandler(MemberBalanceCentralException.class)
    ProblemDetail memberBalanceCentralProblem(
            MemberBalanceCentralException exception,
            HttpServletRequest request) {
        var language = language(request);
        HttpStatus status = switch (exception.getKind()) {
            case CONFLICT -> HttpStatus.CONFLICT;
            case REJECTED -> HttpStatus.UNPROCESSABLE_CONTENT;
            case INVALID_RESPONSE -> HttpStatus.BAD_GATEWAY;
            case UNAVAILABLE, UNAUTHORIZED -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        String code = "MEMBER_BALANCE_CENTRAL_" + exception.getKind().name();
        String detail = switch (language) {
            case EN -> switch (exception.getKind()) {
                case CONFLICT -> "The member balance is reserved at another checkout";
                case REJECTED -> "The member balance operation was rejected";
                default -> "The central member balance service is unavailable";
            };
            case ZH -> switch (exception.getKind()) {
                case CONFLICT -> "会员余额已在其他收银台预留";
                case REJECTED -> "会员余额操作被拒绝";
                default -> "中央会员余额服务当前不可用";
            };
            default -> switch (exception.getKind()) {
                case CONFLICT -> "El saldo del miembro esta reservado en otra caja";
                case REJECTED -> "La operacion de saldo del miembro ha sido rechazada";
                default -> "El servicio central de saldo del miembro no esta disponible";
            };
        };
        var problem = problem(status, code, detail, language, request);
        problem.setProperty("loyaltyFailure", exception.getKind().name());
        if (exception.getStatusCode() != null) {
            problem.setProperty("centralStatus", exception.getStatusCode());
        }
        return problem;
    }

    @ExceptionHandler(VerifactuCertificateApiException.class)
    ProblemDetail verifactuCertificateProblem(
            VerifactuCertificateApiException exception,
            HttpServletRequest request) {
        var language = language(request);
        var fallback = exception.status().is4xxClientError()
                && exception.status() != HttpStatus.BAD_REQUEST
                ? SystemErrorCode.STATE_CONFLICT
                : SystemErrorCode.VALIDATION_ERROR;
        var problem = problem(
                exception.status(), exception.code(),
                localizedExceptionDetail(exception.getMessage(), fallback, language), language, request);
        exception.properties().forEach(problem::setProperty);
        return problem;
    }

    @ExceptionHandler(AuthenticationFailedException.class)
    ProblemDetail authenticationFailed(
            AuthenticationFailedException exception,
            HttpServletRequest request) {
        return systemProblem(HttpStatus.UNAUTHORIZED, SystemErrorCode.AUTHENTICATION_FAILED, request);
    }

    @ExceptionHandler(TerminalDisabledException.class)
    ProblemDetail terminalDisabled(
            TerminalDisabledException exception,
            HttpServletRequest request) {
        return systemProblem(HttpStatus.FORBIDDEN, SystemErrorCode.TERMINAL_DISABLED, request);
    }

    @ExceptionHandler(GestionGroupInvalidPasswordException.class)
    ProblemDetail gestionGroupInvalidPassword(
            GestionGroupInvalidPasswordException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "The current password or PIN is incorrect";
            case ZH -> "当前密码或 PIN 不正确";
            default -> "La contraseña o el PIN actual no es correcto";
        };
        return problem(HttpStatus.FORBIDDEN, GestionGroupInvalidPasswordException.CODE,
                detail, language, request);
    }

    @ExceptionHandler(GestionGroupLockedException.class)
    ProblemDetail gestionGroupLocked(
            GestionGroupLockedException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "This APP GESTION group must be unlocked before use";
            case ZH -> "使用此 APP GESTION 分组前必须先解锁";
            default -> "Este grupo de APP GESTIÓN debe desbloquearse antes de utilizarlo";
        };
        var result = problem(HttpStatus.FORBIDDEN, GestionGroupLockedException.CODE,
                detail, language, request);
        result.setProperty("group", exception.group().name());
        return result;
    }

    @ExceptionHandler(GestionGroupUnlockThrottledException.class)
    ProblemDetail gestionGroupUnlockThrottled(
            GestionGroupUnlockThrottledException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "Too many failed attempts; wait before trying again";
            case ZH -> "失败次数过多，请稍后重试";
            default -> "Demasiados intentos fallidos; espera antes de volver a intentarlo";
        };
        var result = problem(HttpStatus.TOO_MANY_REQUESTS,
                GestionGroupUnlockThrottledException.CODE, detail, language, request);
        result.setProperty("blockedUntil", exception.blockedUntil().toString());
        result.setProperty("retryAfterSeconds", exception.retryAfterSeconds());
        return result;
    }

    @ExceptionHandler(SaleOperationAuthorizationDeniedException.class)
    ProblemDetail saleOperationAuthorizationDenied(
            SaleOperationAuthorizationDeniedException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.FORBIDDEN,
                SaleOperationAuthorizationDeniedException.CODE,
                saleAuthorizationDeniedDetail(language, exception),
                language,
                request);
    }

    @ExceptionHandler(SaleOperationAuthorizationThrottledException.class)
    ProblemDetail saleOperationAuthorizationThrottled(
            SaleOperationAuthorizationThrottledException exception,
            HttpServletRequest request) {
        var language = language(request);
        var problem = problem(
                HttpStatus.TOO_MANY_REQUESTS,
                SaleOperationAuthorizationThrottledException.CODE,
                saleAuthorizationThrottledDetail(language),
                language,
                request);
        problem.setProperty("blockedUntil", exception.blockedUntil().toString());
        problem.setProperty("retryAfterSeconds", exception.retryAfterSeconds());
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validationFailed(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = requiredFieldDetail(exception, language)
                .orElseGet(() -> messages.system(SystemErrorCode.VALIDATION_ERROR, language));
        return problem(HttpStatus.BAD_REQUEST, SystemErrorCode.VALIDATION_ERROR.name(), detail, language, request);
    }

    @ExceptionHandler(LicenseValidationException.class)
    ProblemDetail invalidLicense(
            LicenseValidationException exception,
            HttpServletRequest request) {
        return systemProblem(HttpStatus.UNPROCESSABLE_CONTENT, SystemErrorCode.INVALID_LICENSE, request);
    }

    @ExceptionHandler(com.tpverp.backend.licensing.application.InitialSetupException.class)
    ProblemDetail initialSetupUnavailable(
            com.tpverp.backend.licensing.application.InitialSetupException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (exception.reason()) {
            case INITIAL_SETUP_NOT_EMPTY -> switch (language) {
                case EN -> "This installation already contains business data";
                case ZH -> "此安装已包含业务数据";
                default -> "Esta instalación ya contiene datos de negocio";
            };
            case INITIAL_ADMIN_SETUP_UNAVAILABLE -> switch (language) {
                case EN -> "Sign in with the current administrator credentials to continue setup";
                case ZH -> "请使用当前管理员凭据登录以继续设置";
                default -> "Accede con las credenciales actuales del administrador para continuar la configuración";
            };
        };
        return problem(HttpStatus.CONFLICT, exception.reason().name(), detail, language, request);
    }

    @ExceptionHandler(TicketNotFoundException.class)
    ProblemDetail ticketNotFound(
            TicketNotFoundException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.NOT_FOUND,
                TicketNotFoundException.CODE,
                localizedExceptionDetail(
                        exception.getMessage(), SystemErrorCode.VALIDATION_ERROR, language),
                language,
                request);
    }

    @ExceptionHandler(com.tpverp.backend.document.InvoicePartyTaxIdException.class)
    ProblemDetail invoicePartyTaxId(com.tpverp.backend.document.InvoicePartyTaxIdException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, exception.code(),
                localizedExceptionDetail(exception.getMessage(), SystemErrorCode.VALIDATION_ERROR, language),
                language, request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalidArgument(
            IllegalArgumentException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.BAD_REQUEST,
                SystemErrorCode.VALIDATION_ERROR.name(),
                localizedExceptionDetail(exception.getMessage(), SystemErrorCode.VALIDATION_ERROR, language),
                language,
                request);
    }

    @ExceptionHandler(RefundTenderOverrideRequiredException.class)
    ProblemDetail refundTenderOverrideRequired(
            RefundTenderOverrideRequiredException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "The selected refund method differs from the original payment method and requires authorization";
            case ZH -> "所选退款方式与原付款方式不同，需要授权";
            default -> "La forma de devolución no coincide con el pago original y requiere autorización";
        };
        return problem(
                HttpStatus.CONFLICT,
                RefundTenderOverrideRequiredException.CODE,
                detail,
                language,
                request);
    }

    @ExceptionHandler(TicketHasPreviousReturnsException.class)
    ProblemDetail ticketHasPreviousReturns(
            TicketHasPreviousReturnsException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.CONFLICT,
                TicketHasPreviousReturnsException.CODE,
                localizedExceptionDetail(
                        exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
    }

    @ExceptionHandler(TicketAlreadyInvoicedException.class)
    ProblemDetail ticketAlreadyInvoiced(
            TicketAlreadyInvoicedException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.CONFLICT,
                TicketAlreadyInvoicedException.CODE,
                localizedExceptionDetail(
                        exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
    }

    @ExceptionHandler(TicketGeneratedVoucherAlreadyUsedException.class)
    ProblemDetail ticketGeneratedVoucherAlreadyUsed(
            TicketGeneratedVoucherAlreadyUsedException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "This ticket cannot be cancelled because it generated a voucher that has already been used.";
            case ZH -> "无法作废此小票，因为它生成的代金券已被使用。";
            default -> "No se puede anular este ticket porque generó un vale que ya se ha utilizado.";
        };
        return problem(
                HttpStatus.CONFLICT,
                TicketGeneratedVoucherAlreadyUsedException.CODE,
                detail,
                language,
                request);
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail notFound(
            NoSuchElementException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "Resource not found";
            case ZH -> "未找到资源";
            default -> "Recurso no encontrado";
        };
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", detail, language, request);
    }

    @ExceptionHandler(DocumentTemplateRequiredException.class)
    ProblemDetail documentTemplateRequired(
            DocumentTemplateRequiredException exception,
            HttpServletRequest request) {
        var language = language(request);
        var problem = problem(
                HttpStatus.CONFLICT,
                DocumentTemplateRequiredException.CODE,
                localizedExceptionDetail(
                        exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
        problem.setProperty("documentType", exception.documentType().name());
        problem.setProperty("format", exception.format().name());
        return problem;
    }

    @ExceptionHandler(MemberBalanceReservationConflictException.class)
    ProblemDetail memberBalanceReservationConflictProblem(
            MemberBalanceReservationConflictException exception,
            HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "MEMBER_BALANCE_RESERVED_ELSEWHERE",
                exception.getMessage(), language(request), request);
    }

    @ExceptionHandler(MemberBalanceOfficialSyncRequiredException.class)
    ProblemDetail memberBalanceOfficialSyncRequired(
            MemberBalanceOfficialSyncRequiredException exception,
            HttpServletRequest request) {
        var language = language(request);
        var problem = problem(
                HttpStatus.CONFLICT,
                SystemErrorCode.STATE_CONFLICT.name(),
                localizedExceptionDetail(exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
        // Keep the established HTTP code while preserving the precise audit cause.
        ApiExceptionContext.record(
                request,
                MemberBalanceOfficialSyncRequiredException.CODE,
                ApiExceptionContext.API_EXCEPTION_HANDLER_STAGE);
        return problem;
    }

    @ExceptionHandler(FiscalProductCapabilityViolationException.class)
    ProblemDetail fiscalProductCapabilityViolation(
            FiscalProductCapabilityViolationException exception,
            HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT,
                FiscalProductCapabilityViolationException.CODE,
                exception.getMessage(), language(request), request);
    }

    @ExceptionHandler(FiscalQrUnavailableException.class)
    ProblemDetail fiscalQrUnavailable(
            FiscalQrUnavailableException exception,
            HttpServletRequest request) {
        var language = language(request);
        var problem = problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                FiscalQrUnavailableException.CODE,
                localizedExceptionDetail(
                        exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
        problem.setProperty("documentId", exception.documentId().toString());
        problem.setProperty("fiscalQrFailure", exception.reason().name());
        problem.setProperty("retryable", exception.retryable());
        return problem;
    }

    @ExceptionHandler(com.tpverp.backend.catalog.ProductBulkEditConflictException.class)
    ProblemDetail bulkEditVersionConflict(
            com.tpverp.backend.catalog.ProductBulkEditConflictException exception,
            HttpServletRequest request) {
        var language = language(request);
        boolean listConflict = exception.conflicts().isEmpty();
        String detail = switch (language) {
            case EN -> listConflict
                    ? "The saved list has changed. Reload its current version before continuing."
                    : "A product in this list has changed. Review its current data before applying your changes.";
            case ZH -> listConflict
                    ? "已保存的列表已更改。请重新加载当前版本后再继续。"
                    : "列表中的商品已更改。请先检查商品的当前数据，再应用您的更改。";
            default -> listConflict
                    ? "La lista guardada ha cambiado. Recarga su versión actual antes de continuar."
                    : "Un producto de esta lista ha cambiado. Revisa sus datos actuales antes de aplicar tus cambios.";
        };
        var response = problem(HttpStatus.CONFLICT, exception.code(), detail, language, request);
        response.setProperty("draftId", exception.draftId());
        if (listConflict) {
            response.setProperty("expectedVersion", exception.expectedVersion());
            response.setProperty("actualVersion", exception.actualVersion());
        } else {
            response.setProperty("conflicts", exception.conflicts());
        }
        return response;
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail stateConflict(
            IllegalStateException exception,
            HttpServletRequest request) {
        var language = language(request);
        if ("message.smtp.encryption_key_missing".equals(exception.getMessage())) {
            return problem(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage(),
                    localizedExceptionDetail(exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                    language, request);
        }
        var traceId = CorrelationIdFilter.getOrCreate(request);
        LOGGER.warn(
                "State conflict traceId={} method={} path={} reason={}",
                traceId,
                request.getMethod(),
                request.getRequestURI(),
                safeStateConflictReason(exception.getMessage()));
        return problem(
                HttpStatus.CONFLICT,
                SystemErrorCode.STATE_CONFLICT.name(),
                localizedExceptionDetail(exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
    }

    @ExceptionHandler(WarehouseExcelImportSnapshotException.class)
    ProblemDetail warehouseExcelImportSnapshotStale(
            WarehouseExcelImportSnapshotException exception,
            HttpServletRequest request) {
        var language = language(request);
        if ("EXCEL_IMPORT_REVIEW_REQUIRED".equals(exception.getMessage())) {
            var detail = switch (language) {
                case EN -> "The imported document data changed. Open Import Excel, review and import it again before saving or confirming. The pending supplier update has not been discarded.";
                case ZH -> "导入后单据数据已更改。请打开 Excel 导入，重新检查并导入后再保存或确认。待更新的供应商设置未被删除。";
                default -> "Los datos del documento importado han cambiado. Abre Importar Excel, revisa e importa de nuevo antes de guardar o confirmar. No se ha eliminado la actualización pendiente del proveedor.";
            };
            return problem(HttpStatus.CONFLICT, "EXCEL_IMPORT_REVIEW_REQUIRED", detail, language, request);
        }
        var detail = switch (language) {
            case EN -> "The warehouse Excel snapshot is stale. Save the document again after reviewing it.";
            case ZH -> "仓库 Excel 快照已过期。请重新检查后保存单据。";
            default -> "La instantánea Excel del almacén está obsoleta. Revisa y guarda de nuevo el documento.";
        };
        return problem(HttpStatus.CONFLICT, "VERSION_STALE", detail, language, request);
    }

    @ExceptionHandler(SafeRetirementStaleStateException.class)
    ProblemDetail safeRetirementStaleState(
            SafeRetirementStaleStateException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "The record changed while it was being retired. Refresh and try again.";
            case ZH -> "记录在停用过程中发生了变化。请刷新后重试。";
            default -> "El registro cambió durante la retirada. Actualiza y vuelve a intentarlo.";
        };
        return problem(HttpStatus.CONFLICT, "STALE_STATE", detail, language, request);
    }

    @ExceptionHandler(ProtectedSystemProductException.class)
    ProblemDetail protectedSystemProduct(
            ProtectedSystemProductException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> "The system product with code 0 cannot be retired.";
            case ZH -> "代码为 0 的系统商品不能停用。";
            default -> "El producto de sistema con código 0 no se puede retirar.";
        };
        return problem(HttpStatus.CONFLICT, "PROTECTED_SYSTEM_PRODUCT", detail, language, request);
    }

    @ExceptionHandler(ProductClassificationVersionConflictException.class)
    ProblemDetail productClassificationVersionConflict(
            ProductClassificationVersionConflictException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = messages.system(SystemErrorCode.PRODUCT_VERSION_CONFLICT, language);
        var response = problem(
                HttpStatus.CONFLICT, SystemErrorCode.PRODUCT_VERSION_CONFLICT.name(), detail, language, request);
        response.setProperty("action", "RELOAD_PRODUCTS");
        response.setProperty("retryable", true);
        response.setProperty("conflicts", exception.conflicts());
        return response;
    }

    @ExceptionHandler(PaymentSessionClosedException.class)
    ProblemDetail paymentSessionClosed(
            PaymentSessionClosedException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = switch (language) {
            case EN -> exception.retryable()
                    ? "The previous payment session was cancelled. A new checkout is required."
                    : "The payment session has already been finalized.";
            case ZH -> exception.retryable()
                    ? "上一个付款会话已取消，需要创建新的结账会话。"
                    : "付款会话已完成。";
            default -> exception.retryable()
                    ? "La sesión de cobro anterior fue cancelada. Es necesario iniciar un cobro nuevo."
                    : "La sesión de cobro ya fue finalizada.";
        };
        var problem = problem(
                HttpStatus.CONFLICT,
                PaymentSessionClosedException.CODE,
                detail,
                language,
                request);
        problem.setProperty("paymentSessionStatus", exception.status().name());
        problem.setProperty("retryable", exception.retryable());
        return problem;
    }

    @ExceptionHandler(CustomerCreditLimitExceededException.class)
    ProblemDetail customerCreditLimitExceeded(
            CustomerCreditLimitExceededException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.CONFLICT,
                CustomerCreditLimitExceededException.CODE,
                localizedExceptionDetail(exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
    }

    @ExceptionHandler(GenericSaleConfirmationBlockedException.class)
    ProblemDetail genericSaleConfirmationBlocked(
            GenericSaleConfirmationBlockedException exception,
            HttpServletRequest request) {
        var language = language(request);
        var detail = exception.reason()
                == GenericSaleConfirmationBlockedException.Reason.MISMATCH
                ? switch (language) {
                    case EN -> "The sales draft changed after it was authorized. Recreate it before confirming.";
                    case ZH -> "销售草稿在授权后已更改。请重新创建后再确认。";
                    default -> "El borrador de venta cambió después de autorizarse. Vuelva a crearlo antes de confirmarlo.";
                }
                : switch (language) {
                    case EN -> "The sales draft has no persisted authorization manifest. Recreate it before confirming.";
                    case ZH -> "销售草稿没有持久化的授权清单。请重新创建后再确认。";
                    default -> "El borrador de venta no tiene un manifiesto de autorización persistido. Vuelva a crearlo antes de confirmarlo.";
                };
        return problem(
                HttpStatus.CONFLICT,
                exception.code(),
                detail,
                language,
                request);
    }

    @ExceptionHandler(RoleInUseException.class)
    ProblemDetail roleInUse(RoleInUseException exception, HttpServletRequest request) {
        var language = language(request);
        long count = exception.assignedUsers();
        var detail = switch (language) {
            case EN -> count == 1
                    ? "The role is assigned to 1 user. Reassign that user before deleting it."
                    : "The role is assigned to %d users. Reassign them before deleting it.".formatted(count);
            case ZH -> "该角色已分配给 %d 个用户。请先重新分配这些用户，然后再删除该角色。".formatted(count);
            default -> count == 1
                    ? "El rol está asignado a 1 usuario. Reasígnalo antes de eliminar el rol."
                    : "El rol está asignado a %d usuarios. Reasígnalos antes de eliminar el rol.".formatted(count);
        };
        var problem = problem(HttpStatus.CONFLICT, "ROLE_IN_USE", detail, language, request);
        problem.setProperty("assignedUsers", count);
        return problem;
    }

    @ExceptionHandler(WarehouseConfirmationException.class)
    ProblemDetail warehouseConfirmationConflict(
            WarehouseConfirmationException exception,
            HttpServletRequest request) {
        var language = language(request);
        return problem(
                HttpStatus.CONFLICT,
                SystemErrorCode.STATE_CONFLICT.name(),
                localizedExceptionDetail(exception.getMessage(), SystemErrorCode.STATE_CONFLICT, language),
                language,
                request);
    }

    private String localizedExceptionDetail(
            String detail,
            SystemErrorCode fallbackCode,
            SupportedLanguage language) {
        return messages.legacy(detail, language).orElseGet(() ->
                messages.system(fallbackCode, language));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrityConflict(
            DataIntegrityViolationException exception,
            HttpServletRequest request) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                    && "cash_activity_daily_limit".equals(violation.getConstraintName())
                    || cause instanceof java.sql.SQLException sql
                    && "23514".equals(sql.getSQLState())
                    && sql.getMessage() != null && sql.getMessage().contains("cash_activity_daily_limit")) {
                var language = language(request);
                var detail = switch (language) {
                    case EN -> "This store has reached the limit of 999 cash activities for this day. The operation was not saved.";
                    case ZH -> "该门店当天的现金活动已达到999条上限。本次操作未保存。";
                    default -> "Esta tienda ha alcanzado el límite de 999 actividades de caja de este día. La operación no se ha guardado.";
                };
                return problem(HttpStatus.CONFLICT, "CASH_ACTIVITY_DAILY_LIMIT", detail, language, request);
            }
        }
        return systemProblem(HttpStatus.CONFLICT, SystemErrorCode.DATA_INTEGRITY_CONFLICT, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ProblemDetail methodNotSupported(
            HttpRequestMethodNotSupportedException exception,
            HttpServletRequest request) {
        var language = language(request);
        var method = Optional.ofNullable(exception.getMethod()).orElse(request == null ? "" : request.getMethod());
        var supportedMethods = supportedMethods(exception.getSupportedMethods());
        var detail = safeMethodNotSupportedDetail(method, supportedMethods, language);
        var problem = problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", detail, language, request);
        problem.setProperty("method", method);
        problem.setProperty("supportedMethods", supportedMethods);
        return problem;
    }

    private ProblemDetail systemProblem(HttpStatus status, SystemErrorCode code, HttpServletRequest request) {
        var language = language(request);
        return problem(status, code.name(), messages.system(code, language), language, request);
    }

    private Optional<String> requiredFieldDetail(
            MethodArgumentNotValidException exception,
            SupportedLanguage language) {
        return exception.getBindingResult().getFieldErrors().stream()
                .filter(ApiExceptionHandler::isRequiredError)
                .flatMap(error -> RequiredField.from(error.getObjectName(), error.getField()).stream())
                .findFirst()
                .map(field -> messages.required(field, language));
    }

    private static boolean isRequiredError(FieldError error) {
        var codes = error.getCodes();
        if (codes == null) {
            return false;
        }
        return Arrays.stream(codes)
                .anyMatch(code -> code.startsWith("NotBlank")
                        || code.startsWith("NotNull")
                        || code.startsWith("NotEmpty"));
    }

    private ProblemDetail problem(HttpStatus status, String code, String detail, SupportedLanguage language,
            HttpServletRequest request) {
        var stableCode = ApiExceptionContext.normalizeCode(code);
        ApiExceptionContext.record(request, stableCode, ApiExceptionContext.API_EXCEPTION_HANDLER_STAGE);
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:tpv-erp:error:" + stableCode));
        problem.setProperty("code", stableCode);
        problem.setProperty("locale", language.localeCode());
        problem.setProperty("traceId", CorrelationIdFilter.getOrCreate(request));
        return problem;
    }

    private static String supportedMethods(String[] methods) {
        if (methods == null || methods.length == 0) {
            return "";
        }
        return String.join(", ", methods);
    }

    private static String safeMethodNotSupportedDetail(
            String method, String supportedMethods, SupportedLanguage language) {
        return switch (language) {
            case EN -> "Method %s is not allowed. Use %s.".formatted(method, supportedMethods);
            case ZH -> "不允许使用 %s 方法。请使用 %s。".formatted(method, supportedMethods);
            default -> "Método %s no permitido. Usa %s.".formatted(method, supportedMethods);
        };
    }

    private static String safeStateConflictReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "unspecified";
        }
        var normalized = reason.replaceAll("[\\r\\n\\t]", " ").trim();
        return normalized.matches("[A-Za-z0-9_.:-]{1,256}")
                ? normalized
                : "localized_or_dynamic_reason";
    }

    private static SupportedLanguage language(HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserAccount user) {
            return user.getIdioma();
        }
        if (request == null) {
            return SupportedLanguage.ES;
        }
        return SupportedLanguage.fromHeader(request.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
    }

    private static String saleAuthorizationDeniedDetail(
            SupportedLanguage language,
            SaleOperationAuthorizationDeniedException exception) {
        if (exception.getCause() instanceof OperationalAuthorizationCredentialsException credentials) {
            return switch (credentials.kind()) {
                case CURRENT_PASSWORD -> switch (language) {
                    case EN -> "The password is incorrect. Try again.";
                    case ZH -> "密码错误，请重试。";
                    default -> "La contraseña es incorrecta. Inténtalo de nuevo.";
                };
                case DELEGATED_CREDENTIALS -> switch (language) {
                    case EN -> "The authorizer username or password is incorrect.";
                    case ZH -> "授权人的用户名或密码错误。";
                    default -> "El usuario o la contraseña del autorizador son incorrectos.";
                };
            };
        }
        return switch (language) {
            case EN -> "Operational authorization was denied";
            case ZH -> "操作授权已被拒绝";
            default -> "La autorización operativa ha sido rechazada";
        };
    }

    private static String saleAuthorizationThrottledDetail(
            SupportedLanguage language) {
        return switch (language) {
            case EN -> "Too many authorization attempts. Try again later";
            case ZH -> "授权尝试次数过多，请稍后重试";
            default -> "Demasiados intentos de autorización. Inténtalo de nuevo más tarde";
        };
    }
}
