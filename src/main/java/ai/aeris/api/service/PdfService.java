package ai.aeris.api.service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Branded PDF renderer. Documents are authored as HTML in the Aeris medical
 * design language (Questrial display, Urbanist text, deep-teal accents) and
 * rendered through openhtmltopdf with fully embedded fonts. The LLM narrative
 * slot is filled only with real generated content once the grounded service is
 * live — it never carries placeholder clinical claims.
 */
@Component
public class PdfService {

  private static String fontCss() {
    StringBuilder css = new StringBuilder();
    css.append("@font-face{font-family:'Questrial';font-style:normal;font-weight:400;src:url('fonts/Questrial-400.ttf');}");
    css.append("@font-face{font-family:'Urbanist';font-style:normal;font-weight:400;src:url('fonts/Urbanist-400.ttf');}");
    css.append("@font-face{font-family:'Urbanist';font-style:normal;font-weight:600;src:url('fonts/Urbanist-600.ttf');}");
    css.append("@font-face{font-family:'Urbanist';font-style:normal;font-weight:700;src:url('fonts/Urbanist-700.ttf');}");
    return css.toString();
  }

  /** Shared brand shell: header band, typographic system, page footer with counters. */
  public String shell(String title, String subtitle, String bodyHtml, String footerNote) {
    return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"/><style>"
      + fontCss()
      + "@page{size:A4;margin:32mm 16mm 26mm 16mm;"
      + "@bottom-left{content:'Aeris · research prototype · synthetic data only';font-family:Urbanist;font-size:7.5pt;color:#7b9089;}"
      + "@bottom-right{content:'Page ' counter(page) ' / ' counter(pages);font-family:Urbanist;font-size:7.5pt;color:#7b9089;}}"
      + "body{font-family:Urbanist;font-size:9.5pt;color:#1c2b2b;line-height:1.55;}"
      + ".band{background:#0e2f2c;color:#dff5ec;padding:16pt 18pt;border-radius:6pt;}"
      + ".band .mark{font-family:Questrial;font-size:16pt;letter-spacing:.2em;}"
      + ".band .mark span{color:#7fd6c2;}"
      + ".band h1{font-family:Questrial;font-weight:400;font-size:20pt;margin:8pt 0 3pt;letter-spacing:-.01em;}"
      + ".band .sub{font-size:9pt;color:#a9d8cb;}"
      + "h2{font-family:Questrial;font-weight:400;font-size:13pt;color:#0e2f2c;border-bottom:1.4pt solid #bcd9cf;padding-bottom:4pt;margin:18pt 0 8pt;letter-spacing:.02em;}"
      + "h3{font-size:10.5pt;margin:12pt 0 4pt;color:#173f38;}"
      + "table{width:100%;border-collapse:collapse;margin:6pt 0 10pt;}"
      + "th{background:#eef6f2;text-align:left;font-size:7.8pt;text-transform:uppercase;letter-spacing:.08em;color:#3c6a5e;padding:6pt 7pt;border-bottom:.8pt solid #cfe2da;}"
      + "td{padding:5.5pt 7pt;border-bottom:.6pt solid #e2ece7;font-size:9pt;vertical-align:top;}"
      + "td.n{font-weight:700;}"
      + ".kv{display:inline-block;width:31%;margin:0 2% 7pt 0;vertical-align:top;}"
      + ".kv b{display:block;font-size:7.2pt;text-transform:uppercase;letter-spacing:.1em;color:#6f8a80;font-weight:600;}"
      + ".kv span{font-size:9.5pt;color:#14272d;}"
      + ".callout{background:#eef6f2;border:1pt solid #cfe2da;border-left:3pt solid #146f6a;border-radius:4pt;padding:9pt 11pt;margin:10pt 0;font-size:8.8pt;color:#2c4a42;}"
      + ".callout.warn{background:#faf2e3;border-color:#ecd9b2;border-left-color:#c39a45;}"
      + ".pill{display:inline-block;font-size:7.4pt;font-weight:700;letter-spacing:.08em;text-transform:uppercase;border-radius:8pt;padding:3pt 8pt;margin-right:5pt;}"
      + ".pill.ok{background:#e2f2e6;color:#256d4f;}.pill.warn{background:#faf0da;color:#8a5a23;}.pill.alert{background:#f7e5e0;color:#a04c38;}.pill.muted{background:#eef1f0;color:#5f736c;}"
      + ".ai-block{border:1pt dashed #9cc7b8;border-radius:6pt;padding:10pt 12pt;margin:10pt 0;background:#f7fbf9;page-break-inside:avoid;}"
      + ".ai-block .tag{font-size:7.4pt;font-weight:700;letter-spacing:.1em;text-transform:uppercase;color:#2c6a5c;}"
      + ".ai-block p{margin:5pt 0 0;font-size:9pt;}"
      + ".sig{margin-top:22pt;border-top:.8pt solid #cfe2da;padding-top:8pt;font-size:8.5pt;color:#5f736c;page-break-inside:avoid;}"
      + ".footer-note{margin-top:14pt;font-size:7.6pt;color:#7b9089;}"
      + "ul{margin:4pt 0 8pt 14pt;padding:0;}li{margin:2.5pt 0;}"
      + "tr{page-break-inside:avoid;}"
      + "</style></head><body>"
      + "<div class=\"band\"><div class=\"mark\">AERIS<span>.</span></div><h1>" + esc(title) + "</h1><div class=\"sub\">" + subtitle + "</div></div>"
      + bodyHtml
      + "<div class=\"footer-note\">" + footerNote + "</div>"
      + "</body></html>";
  }

  public byte[] render(String html) {
    try (InputStream questrial = new ClassPathResource("fonts/Questrial-400.ttf").getInputStream();
         InputStream u400 = new ClassPathResource("fonts/Urbanist-400.ttf").getInputStream();
         InputStream u600 = new ClassPathResource("fonts/Urbanist-600.ttf").getInputStream();
         InputStream u700 = new ClassPathResource("fonts/Urbanist-700.ttf").getInputStream();
         ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      com.openhtmltopdf.util.XRLog.setLoggingEnabled(false);
      com.openhtmltopdf.pdfboxout.PdfRendererBuilder builder = new com.openhtmltopdf.pdfboxout.PdfRendererBuilder();
      builder.useFastMode();
      builder.withHtmlContent(html, null);
      builder.useFont(() -> questrial, "Questrial", 400, FontStyle.NORMAL, true);
      builder.useFont(() -> u400, "Urbanist", 400, FontStyle.NORMAL, true);
      builder.useFont(() -> u600, "Urbanist", 600, FontStyle.NORMAL, true);
      builder.useFont(() -> u700, "Urbanist", 700, FontStyle.NORMAL, true);
      builder.toStream(out);
      builder.run();
      return out.toByteArray();
    } catch (Exception e) {
      throw new IllegalStateException("Could not render PDF document", e);
    }
  }

  public static String esc(String raw) {
    if (raw == null) return "";
    return raw.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");
  }

  public static String iso(Object raw) {
    if (raw == null) return "—";
    String text = String.valueOf(raw);
    return text.length() >= 10 ? text.substring(0, 10) : text;
  }

  public static String dateTime(Object raw) {
    if (raw == null) return "—";
    String text = String.valueOf(raw);
    return text.length() >= 16 ? text.replace("T", " ").substring(0, 16) : text;
  }
}
