package rvn.commands;

import static java.lang.Boolean.FALSE;
import static java.lang.Boolean.TRUE;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import io.netty.util.concurrent.DefaultPromise;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.Promise;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import rvn.Globals;

/**
 * Remote command client: posts the command tokens to an http command
 * server - e.g. another rvn's {@link CommandHttpServer} - using the
 * netty http client. The host, port and path can be overridden with
 * host=/port=/path= tokens; the default target is this rvn's own
 * command listener.
 *
 * @author wozza
 */
class ClientCommands {

    static final String GROUP = "client";
    static final String GROUP_DESCRIPTION = "Remote command client - send args to an http command server.";

    private static final Logger log = LoggerFactory.getLogger(ClientCommands.class);

    private final CommandContext ctx;

    ClientCommands(CommandContext ctx) {
        this.ctx = ctx;
    }

    /** the completion group candidate for this command container */
    CommandGroup group() {
        return new CommandGroup(GROUP, GROUP_DESCRIPTION);
    }

    CommandHandler client() {
        return new CommandHandler(GROUP, "client", "client",
                "client [host=<host>] [port=<port>] [path=<path>] <token>...",
                "Posts the tokens to an http command server, defaulting to this rvn's command listener.") {

            @Override
            public List<String> completions(String input) {
                List<String> candidates = new ArrayList<>();
                addIfPrefix(candidates, input, "host=");
                addIfPrefix(candidates, input, "port=");
                addIfPrefix(candidates, input, "path=");
                return candidates;
            }

            @Override
            public Boolean execute(String command) {
                String args = normalize(command);
                if (args == null) {
                    return FALSE;
                }
                String host = "localhost";
                int port = -1;
                String path = "/command";
                StringBuilder body = new StringBuilder();
                for (String token : args.trim().split("\\s+")) {
                    if (token.isEmpty()) {
                        continue;
                    }
                    String lower = token.toLowerCase();
                    if (lower.startsWith("host=")) {
                        host = token.substring("host=".length()).trim();
                    } else if (lower.startsWith("port=")) {
                        try {
                            port = Integer.parseInt(token.substring("port=".length()).trim());
                        } catch (NumberFormatException x) {
                            log.warn("client: bad port {}", token);
                        }
                    } else if (lower.startsWith("path=")) {
                        path = token.substring("path=".length()).trim();
                    } else {
                        if (body.length() > 0) {
                            body.append(' ');
                        }
                        body.append(token);
                    }
                }
                if (body.length() == 0) {
                    log.info("usage: client [host=<host>] [port=<port>] [path=<path>] <token>... - posts the tokens to the http command server");
                    return TRUE;
                }
                if (port <= 0) {
                    port = CommandHttpServer.boundPort > 0 ? CommandHttpServer.boundPort : (Globals.config == null ? 0 : Globals.config.commandPort);
                }
                if (port <= 0) {
                    log.warn("client: no port - pass port=<port> or configure commandPort");
                    return TRUE;
                }
                try {
                    log.info("client posting to {}:{}{}", host, port, path);
                    String response = post(host, port, path, body.toString());
                    log.info("client response {}", response);
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                    log.warn("client {}:{}{} interrupted", host, port, path);
                } catch (TimeoutException x) {
                    log.warn("client {}:{}{} timed out", host, port, path);
                } catch (Exception x) {
                    log.warn("client {}:{}{} failed {}", host, port, path, x.getMessage());
                }
                return TRUE;
            }
        };
    }

    /** POST the body to http://host:port/path and wait for the response */
    private static String post(String host, int port, String path, String body) throws Exception {
        EventLoopGroup group = new NioEventLoopGroup(1);
        try {
            Promise<String> promise = new DefaultPromise<>(GlobalEventExecutor.INSTANCE);
            Bootstrap bootstrap = new Bootstrap();
            bootstrap.group(group)
                    .channel(NioSocketChannel.class)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10000)
                    .handler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ch.pipeline()
                                    .addLast(new HttpClientCodec())
                                    .addLast(new HttpObjectAggregator(65536))
                                    .addLast(new ResponseHandler(promise));
                        }
                    });
            DefaultFullHttpRequest request = new DefaultFullHttpRequest(
                    HttpVersion.HTTP_1_1, HttpMethod.POST, path,
                    Unpooled.copiedBuffer(body, CharsetUtil.UTF_8));
            request.headers().set(HttpHeaderNames.HOST, host + ":" + port);
            request.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=UTF-8");
            request.headers().set(HttpHeaderNames.CONTENT_LENGTH, request.content().readableBytes());
            Channel connect = bootstrap.connect(host, port).sync().channel();
            // the request is only sent once the connection is up
            connect.writeAndFlush(request);
            return promise.get(30, TimeUnit.SECONDS);
        } finally {
            group.shutdownGracefully();
        }
    }

    /** completes the promise with the response, or fails it when the connection drops */
    private static class ResponseHandler extends SimpleChannelInboundHandler<FullHttpResponse> {

        private final Promise<String> promise;

        ResponseHandler(Promise<String> promise) {
            this.promise = promise;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, FullHttpResponse msg) {
            // read the content here - the handler auto-releases the message afterwards
            promise.setSuccess(msg.status() + " " + msg.content().toString(CharsetUtil.UTF_8));
            ctx.close();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            failQuietly("connection closed without a response");
            ctx.close();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            failQuietly(cause.getMessage());
            ctx.close();
        }

        private void failQuietly(String message) {
            if (!promise.isDone()) {
                promise.setFailure(new IOException(message));
            }
        }
    }
}