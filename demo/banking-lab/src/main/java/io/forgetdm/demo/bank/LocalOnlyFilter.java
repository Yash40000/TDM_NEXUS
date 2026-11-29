package io.forgetdm.demo.bank;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.URI;

/** Loopback demonstration, not a deployed bank. Reject cross-site writes and DNS-rebinding hosts. */
@Component
public class LocalOnlyFilter implements Filter {
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest r=(HttpServletRequest)request; HttpServletResponse out=(HttpServletResponse)response;
        String host=r.getServerName();
        if (!host.equals("localhost") && !host.equals("127.0.0.1") && !host.equals("[::1]") && !host.equals("::1")) { out.sendError(403); return; }
        String origin=r.getHeader("Origin");
        if (origin!=null) {
            try { URI u=URI.create(origin); if (!u.getHost().equals(host) || u.getPort()!=r.getServerPort()) { out.sendError(403); return; } }
            catch (RuntimeException e) { out.sendError(403); return; }
        }
        if (!r.getMethod().equals("GET") && !r.getMethod().equals("HEAD") && !"application/json".equalsIgnoreCase(r.getContentType()==null?"":r.getContentType().split(";")[0])) { out.sendError(415); return; }
        if (r.getContentLengthLong()>2_000_000) { out.sendError(413); return; }
        out.setHeader("X-Content-Type-Options","nosniff");
        out.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; frame-ancestors 'none'");
        out.setHeader("Cache-Control","no-store");
        chain.doFilter(request,response);
    }
}
