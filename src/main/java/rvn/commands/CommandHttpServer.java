package rvn.commands;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpRequestDecoder;
import io.netty.handler.codec.http.HttpResponseEncoder;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.util.CharsetUtil;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import rvn.Startable;

/**
 * A simple http based command listener - the same verbs as the jline console.
 * Plain HTTP; binds the configured "commandPort" (0, the default, lets the OS
 * pick an ephemeral port which is logged at startup).
 *
 * <ul>
 * <li>POST /command with the verb in the request body, e.g.
 * <code>curl -d 6 http://localhost:PORT/command</code></li>
 * <li>GET /command?cmd=6 or GET /command/6</li>
 * </ul>
 *
 * The log output produced while the command runs is captured and returned as
 * the response body, so http clients see the same lines the console would.
 *
 * @author wozza
 */
public class CommandHttpServer implements Startable {

    /**
     * the port this listener actually bound - resolved at startup when the
     * configured port is 0 (ephemeral). Used by the client command as the
     * default target.
     */
    public static volatile int boundPort = -1;

    private final Logger log = LoggerFactory.getLogger(this.getClass().getName());

    private final int port;
    private final CommandProcessor processor;
    /** lines logged while an http command runs - drained per request */
    private final List<String> captured = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean capturing = false;

    public CommandHttpServer(int port, CommandProcessor processor) {
        this.port = port;
        this.processor = processor;
    }

    @Override
    public void start() throws Exception {
        // capture console output of http commands so it can be returned
        java.util.logging.Logger.getLogger("").addHandler(new CaptureHandler());

        EventLoopGroup bossGroup = new NioEventLoopGroup(1);
        EventLoopGroup workerGroup = new NioEventLoopGroup();
        try {
            ServerBootstrap b = new ServerBootstrap();
            b.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ch.pipeline()
                                    .addLast(new HttpRequestDecoder())
                                    .addLast(new HttpResponseEncoder())
                                    .addLast(new HttpObjectAggregator(65536))
                                    .addLast(new CommandHandler());
                        }
                    })
                    .option(ChannelOption.SO_BACKLOG, 128)
                    .childOption(ChannelOption.SO_KEEPALIVE, true);

            ChannelFuture f = b.bind(port).sync();
            int bound = ((InetSocketAddress) f.channel().localAddress()).getPort();
            boundPort = bound;
            log.info("http command listener on port {}", bound);
            // netty's event loop threads are daemons - keep serving without blocking
        } catch (Exception ex) {
            bossGroup.shutdownGracefully();
            workerGroup.shutdownGracefully();
            if (hasBindException(ex)) {
                // another rvn instance already holds the command port -
                // not an error, just no http listener for this run
                log.warn("command port {} already in use - no http command listener this run", port);
                return;
            }
            throw ex;
        }
    }

    /** true when the cause chain contains a java.net.BindException */
    private static boolean hasBindException(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof java.net.BindException) {
                return true;
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return false;
    }

    private class CommandHandler extends SimpleChannelInboundHandler<FullHttpRequest> {

        @Override
        protected void channelRead0(io.netty.channel.ChannelHandlerContext ctx, FullHttpRequest req) {
            String command = extractCommand(req);
            FullHttpResponse response;
            if (command == null || command.isEmpty()) {
                response = respond(HttpResponseStatus.NOT_FOUND,
                        "POST /command with the command in the body, GET /command?cmd=<command> or GET /command/<command>");
            } else {
                response = respond(HttpResponseStatus.OK, executeAndCapture(command));
            }
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
        }

        @Override
        public void exceptionCaught(io.netty.channel.ChannelHandlerContext ctx, Throwable cause) {
            log.warn("http command listener {} {}", cause.getClass().getSimpleName(), cause.getMessage());
            ctx.close();
        }
    }

    /** the command from the request body, the cmd query parameter or the path */
    private String extractCommand(FullHttpRequest req) {
        String command = null;
        if (req.method() == HttpMethod.POST || req.method() == HttpMethod.PUT) {
            command = req.content().toString(CharsetUtil.UTF_8);
        }
        if (command == null || command.trim().isEmpty()) {
            QueryStringDecoder decoder = new QueryStringDecoder(req.uri());
            List<String> cmds = decoder.parameters().get("cmd");
            if (cmds != null && !cmds.isEmpty()) {
                command = cmds.get(0);
            } else {
                String path = decoder.path();
                int idx = path.indexOf("/command/");
                if (idx > -1) {
                    command = path.substring(idx + "/command/".length());
                }
            }
        }
        return command == null ? null : command.trim();
    }

    /** run the command, capturing everything logged while it runs */
    private String executeAndCapture(String command) {
        captured.clear();
        capturing = true;
        try {
            processor.processCommand(command);
        } catch (RuntimeException ex) {
            log.warn("http command {} failed {}", command, ex.getMessage());
        } finally {
            capturing = false;
        }
        if (captured.isEmpty()) {
            return "(no output)";
        }
        StringBuilder sb = new StringBuilder();
        synchronized (captured) {
            captured.forEach(line -> sb.append(line).append('\n'));
        }
        return sb.toString();
    }

    /** collects log records while an http command runs */
    private class CaptureHandler extends Handler {

        @Override
        public void publish(LogRecord record) {
            if (capturing) {
                String message = record.getMessage();
                if (record.getThrown() != null) {
                    message = message + " " + record.getThrown();
                }
                captured.add(message);
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() throws SecurityException {
        }
    }

    private static FullHttpResponse respond(HttpResponseStatus status, String body) {
        FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status,
                Unpooled.copiedBuffer(body, CharsetUtil.UTF_8));
        response.headers().set(io.netty.handler.codec.http.HttpHeaders.Names.CONTENT_TYPE, "text/plain; charset=UTF-8");
        response.headers().set(io.netty.handler.codec.http.HttpHeaders.Names.CONTENT_LENGTH, response.content().readableBytes());
        return response;
    }
}