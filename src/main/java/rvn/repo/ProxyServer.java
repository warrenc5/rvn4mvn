package rvn.repo;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.CharsetUtil;
import rvn.Globals;
import rvn.Startable;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ProxyServer implements Startable {

    private final Logger log = LoggerFactory.getLogger(this.getClass().getName());

    private final int port;
    private List<Pattern> blockedUrlPattern;

    public ProxyServer(int port) {
        this.port = port;
    }

    public void updateBlockedUrl(List<Pattern> blockedUrlPattern) {
        this.blockedUrlPattern = blockedUrlPattern;
    }

    public void start() throws Exception {
        // native image: register BC explicitly so netty's SelfSignedCertificate
        // can generate a cert (reflection based provider discovery fails there)
        if (java.security.Security.getProvider("BC") == null) {
            java.security.Security.addProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider());
        }
        SelfSignedCertificate ssc = new SelfSignedCertificate();
        SslContext sslCtx = SslContext.newServerContext(ssc.certificate(), ssc.privateKey());

        EventLoopGroup bossGroup = new NioEventLoopGroup();
        EventLoopGroup workerGroup = new NioEventLoopGroup();
        try {
            ServerBootstrap b = new ServerBootstrap();
            b.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .childHandler(new ProxyServerInitializer(sslCtx))
                    .option(ChannelOption.SO_BACKLOG, 128)
                    .childOption(ChannelOption.SO_KEEPALIVE, true);

            ChannelFuture f = b.bind(port).sync();
            int boundPort = ((java.net.InetSocketAddress) f.channel().localAddress()).getPort();
            System.out.println("Proxy server started on port " + boundPort);
            f.channel().closeFuture().sync();
        } finally {
            workerGroup.shutdownGracefully();
            bossGroup.shutdownGracefully();
        }
    }

    private class ProxyServerInitializer extends ChannelInitializer<SocketChannel> {

        private final SslContext sslCtx;

        ProxyServerInitializer(SslContext sslCtx) {
            this.sslCtx = sslCtx;
        }

        @Override
        protected void initChannel(SocketChannel ch) throws Exception {
            ChannelPipeline p = ch.pipeline();
            //SSLEngine sslEngine = sslCtx.newEngine(ch.alloc());
            //p.addLast(sslCtx.newHandler(ch.alloc()));
            //p.addLast(new SslHandler(sslEngine));
            p.addLast(new HttpRequestDecoder());
            p.addLast(new HttpResponseEncoder());
            p.addLast(new HttpObjectAggregator(65536));
            p.addLast(new ProxyServerHandler());
        }
    }

    private static void closeOnFlush(Channel ch) {
        if (ch.isActive()) {
            ch.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
        }
    }

    private class ProxyServerHandler extends SimpleChannelInboundHandler<HttpObject> {

        private volatile Channel outboundChannel;

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            ctx.pipeline().addFirst(new IdleStateHandler(0, 0, 60));
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (outboundChannel != null) {
                closeOnFlush(outboundChannel);
            }
        }

        @Override
        public void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
            if (outboundChannel == null) {
                if (msg instanceof HttpRequest) {
                    HttpRequest request = (HttpRequest) msg;
                    String url = request.uri();

                    log.info("*****" + url);
                    if (blockedUrlPattern != null && blockedUrlPattern.stream().anyMatch(p -> p.matcher(url).find())) {
                        FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.EXPECTATION_FAILED,
                                Unpooled.copiedBuffer("Blocked URL: " + url, CharsetUtil.UTF_8));
                        response.headers().set(HttpHeaders.Names.CONTENT_TYPE, "text/plain; charset=UTF-8");
                        response.headers().set(HttpHeaders.Names.CONTENT_LENGTH, response.content().readableBytes());
                        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
                        log.warn("blocked " + url);
                        return;
                    }

                    if (serveFromLocalRepository(request, ctx)) {
                        return;
                    }

                    Bootstrap b = new Bootstrap();
                    b.group(ctx.channel().eventLoop())
                            .channel(ctx.channel().getClass())
                            .handler(new ProxyBackendHandler(ctx.channel()))
                            .option(ChannelOption.AUTO_READ, false);

                    int port = 0;
                    String host = request.headers().get(HttpHeaders.Names.HOST);

                    if (url.startsWith("http"))
                    try {
                        port = new URL(url).getPort();
                        if(port == -1)  {
                            if(url.startsWith("http://"))
                                port = 80;
                            else if(url.startsWith("https://"))
                                port = 443;
                        }
                    } catch (Exception x) {
                        log.warn(x.getMessage());
                    } else {
                        InetSocketAddress inet = InetSocketAddress.createUnresolved(url.split(":")[0], Integer.parseInt(url.split(":")[1]));
                        port = inet.getPort();
                    }
                    log.info("->" + host + " " + port);
                    ChannelFuture f = b.connect(host, port);
                    outboundChannel = f.channel();

                    f.addListener((ChannelFutureListener) future -> {
                        if (future.isSuccess()) {
                            ctx.channel().read();
                        } else {
                            ctx.close();
                        }
                    });
                }
            } else {
                outboundChannel.writeAndFlush(msg).addListener((ChannelFutureListener) future -> {
                    if (future.isSuccess()) {
                        ctx.channel().read();
                    } else {
                        future.channel().close();
                    }
                });
            }
        }

        protected void messageReceived(ChannelHandlerContext chc, HttpObject i) throws Exception {
            throw new UnsupportedOperationException("Not supported yet."); // Generated from nbfs://nbhost/SystemFileSystem/Templates/Classes/Code/GeneratedMethodBody
        }

        /**
         * When the request URL matches a configured repositoryRedirects remote
         * root and the artifact exists under the mapped local repository, serve
         * it from the file system. With the wildcard fallback enabled
         * ("* -> *") any repository URL is also searched against the configured
         * repositories paths. Returns true when served locally, otherwise the
         * caller forwards the request upstream as usual.
         */
        private boolean serveFromLocalRepository(HttpRequest request, ChannelHandlerContext ctx) {
            String url = request.uri();
            // longest matching redirect root wins
            String best = null;
            for (String root : Globals.repositoryRedirects.keySet()) {
                if (url.startsWith(root) && (best == null || root.length() > best.length())) {
                    best = root;
                }
            }
            if (best != null) {
                Path local = redirectedFile(best, url);
                if (local != null) {
                    return send(ctx, url, local);
                }
            }
            if (Globals.repositoryWildcardFallback) {
                Path local = wildcardFile(url);
                if (local != null) {
                    return send(ctx, url, local);
                }
            }
            return false;
        }

        /** the local repository file for a redirected URL, or null when absent */
        private Path redirectedFile(String root, String url) {
            String relative = url.substring(root.length());
            while (relative.startsWith("/")) {
                relative = relative.substring(1);
            }
            int query = relative.indexOf('?');
            if (query > -1) {
                relative = relative.substring(0, query);
            }
            Path local = Globals.repositoryRedirects.get(root).resolve(relative);
            if (!Files.isRegularFile(local)) {
                log.trace("redirect miss {} - not in local repository {}", url, local);
                return null;
            }
            return local;
        }

        /**
         * Wildcard fallback: try each trailing segment combination of the URL
         * path against every configured repository root, so the repository root
         * prefix of the remote (maven2, nexus/content/groups/public, ...) is
         * irrelevant - the artifact layout under it matches.
         */
        private Path wildcardFile(String url) {
            if (Globals.repositories == null || Globals.repositories.isEmpty()) {
                return null;
            }
            String path = url.substring(url.indexOf("://") + 3);
            int slash = path.indexOf('/');
            if (slash < 0) {
                return null;
            }
            String[] segments = path.substring(slash + 1).split("/");
            if (segments.length == 0) {
                return null;
            }
            // strip any query from the last segment
            int query = segments[segments.length - 1].indexOf('?');
            if (query > -1) {
                segments[segments.length - 1] = segments[segments.length - 1].substring(0, query);
            }
            // the remote root prefix is unknown - try each trailing combination
            for (int start = 0; start < segments.length; start++) {
                String relative = String.join("/", Arrays.copyOfRange(segments, start, segments.length));
                for (String repo : Globals.repositories) {
                    Path local = Paths.get(repo).resolve(relative);
                    if (Files.isRegularFile(local)) {
                        log.trace("wildcard hit {} - {}", url, local);
                        return local;
                    }
                }
            }
            log.trace("wildcard miss {} - not under any configured repository", url);
            return null;
        }

        /** write the local repository file back to the client */
        private boolean send(ChannelHandlerContext ctx, String url, Path local) {
            try {
                byte[] content = Files.readAllBytes(local);
                FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK,
                        Unpooled.wrappedBuffer(content));
                response.headers().set(HttpHeaders.Names.CONTENT_TYPE, contentType(local));
                response.headers().set(HttpHeaders.Names.CONTENT_LENGTH, content.length);
                ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
                log.debug("serving {} from local repository {}", url, local);
                return true;
            } catch (IOException x) {
                log.warn("reading local repository file {} - {}", local, x.getMessage());
                return false;
            }
        }

        /** best-effort content type from the file extension */
        private static String contentType(Path file) {
            String name = file.getFileName().toString();
            if (name.endsWith(".jar") || name.endsWith(".aar") || name.endsWith(".ear") || name.endsWith(".war")) {
                return "application/java-archive";
            }
            if (name.endsWith(".pom") || name.endsWith(".xml")) {
                return "application/xml";
            }
            return "application/octet-stream";
        }
    }

    class ProxyBackendHandler extends ChannelInboundHandlerAdapter {

        private final Channel clientChannel;

        public ProxyBackendHandler(Channel clientChannel) {
            this.clientChannel = clientChannel;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof HttpResponse) {
                HttpResponse httpResponse = (HttpResponse) msg;
                // Prepare the response status line
                HttpResponseStatus status = httpResponse.status();
                String version = httpResponse.protocolVersion().text();
                String statusLine = version + " " + status.code() + " " + status.reasonPhrase();

                // Prepare the response headers
                HttpHeaders headers = httpResponse.headers();
                StringBuilder headerBuilder = new StringBuilder();
                for (String name : headers.names()) {
                    String value = headers.get(name);
                    headerBuilder.append(name).append(": ").append(value).append("\r\n");
                }

                // Combine the status line and headers and send them to the client
                String responseHeaders = statusLine + "\r\n" + headerBuilder.toString() + "\r\n";
                clientChannel.writeAndFlush(responseHeaders);

                // If it's the last chunk, send an empty chunk to terminate the response
                if (msg instanceof LastHttpContent) {
                    clientChannel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT);
                }
            }

            if (msg instanceof HttpContent) {
                HttpContent httpContent = (HttpContent) msg;
                ByteBuf content = httpContent.content();

                // Send the content of the response to the client
                clientChannel.writeAndFlush(content);

                // If it's the last chunk, send an empty chunk to terminate the response
                if (msg instanceof LastHttpContent) {
                    clientChannel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT);
                }
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (clientChannel.isActive()) {
                clientChannel.writeAndFlush(Unpooled.EMPTY_BUFFER)
                        .addListener(ChannelFutureListener.CLOSE);
            }
            ctx.close();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            cause.printStackTrace();
            ctx.close();
        }
    }
}
