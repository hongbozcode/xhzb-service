package com.xhzb.agent.service.impl;

import com.xhzb.common.exception.ServiceException;
import com.xhzb.agent.domain.AiPrivateFile;
import com.xhzb.nursing.domain.dto.BasicInfo;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.io.Writer;
import java.text.Normalizer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.xhzb.agent.service.impl.HealthAssessmentPythonClient.failure;

/** 在发送模型之前限制解析量，并剔除表单标识符与常见报告标识行。 */
final class AssessmentReportDocument {
    private static final int MAX_TEXT = 100_000;
    private static final Pattern LABELLED_IDENTITY = Pattern.compile(
            "(?im)(?:受检者|体检者|患者|姓名|身份证(?:号码?)?|证件(?:号码?)?|联系方式|联系电话"
                    + "|手机(?:号码?)?|电话号码|出生日期|家庭住址|报告编号|体检编号|病历号|社保卡号"
                    + "|patient\\s*name|date\\s*of\\s*birth|phone|address)\\s*[:：][^\\r\\n]*");
    private static final Pattern ID_NUMBERS = Pattern.compile(
            "(?<![0-9])(?:[0-9]{17}[0-9Xx]|[0-9]{15}|(?:\\+?86[- ]?)?1[3-9][0-9]{9}"
                    + "|0[0-9]{2,3}[- ]?[0-9]{7,8})(?![0-9])");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w.-]+\\.[A-Za-z]{2,}");

    private AssessmentReportDocument() {
    }

    static String read(AiPrivateFileService files, AiPrivateFile file, BasicInfo identity) {
        byte[] bytes;
        try {
            bytes = files.readVerified(file);
        } catch (ServiceException ex) {
            throw failure("PDF_UNAVAILABLE");
        }
        try (PDDocument pdf = AiPrivateFileService.openPdf(bytes)) {
            if (pdf.isEncrypted() || pdf.getNumberOfPages() < 1
                    || pdf.getNumberOfPages() > AiPrivateFileService.MAX_PAGES) {
                throw failure("PDF_INVALID");
            }
            var text = new LimitedTextWriter();
            new PDFTextStripper().writeText(pdf, text);
            String redacted = redact(text.contents.toString(), identity).strip();
            if (redacted.isEmpty()) {
                throw failure("ASSESSMENT_MEDICAL_INSUFFICIENT_EVIDENCE");
            }
            return redacted;
        } catch (IOException ex) {
            throw failure("PDF_INVALID");
        }
    }

    static String redact(String text, BasicInfo identity) {
        String sanitized = normalize(text);
        for (String value : Stream.of(identity.getElderName(), identity.getIdCard(),
                        identity.getElderContact(), identity.getProviderName(), identity.getProviderContact(),
                        identity.getSocialSecurityCard(), identity.getBirthDate())
                .filter(value -> value != null && value.strip().length() >= 2).toList()) {
            String[] characters = normalize(value).strip().split("");
            String expression = String.join("\\s*", Stream.of(characters).map(Pattern::quote).toList());
            sanitized = Pattern.compile(expression, Pattern.CASE_INSENSITIVE).matcher(sanitized)
                    .replaceAll("[已脱敏]");
        }
        sanitized = LABELLED_IDENTITY.matcher(sanitized).replaceAll("[已脱敏]");
        sanitized = ID_NUMBERS.matcher(sanitized).replaceAll("[已脱敏]");
        return EMAIL.matcher(sanitized).replaceAll("[已脱敏]");
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Cf}\\p{Cc}&&[^\\r\\n\\t]]", "");
    }

    /** 文本累积前拦截超限，避免仅在提取完整 PDF 后检查长度。 */
    private static final class LimitedTextWriter extends Writer {
        private final StringBuilder contents = new StringBuilder();

        @Override
        public void write(char[] buffer, int offset, int length) throws IOException {
            if (contents.length() + length > MAX_TEXT) {
                throw new IOException("PDF text limit exceeded");
            }
            contents.append(buffer, offset, length);
        }

        @Override public void flush() {}
        @Override public void close() {}
    }
}
