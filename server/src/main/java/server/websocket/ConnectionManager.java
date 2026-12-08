package server.websocket;

import com.google.gson.Gson;
import org.eclipse.jetty.websocket.api.Session;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ConnectionManager {
    private final Map<Integer, Set<Session>> gameSessions = new ConcurrentHashMap<>();
    private final Gson gson = new Gson();


    public void add(int gameID, Session session) {
        gameSessions.computeIfAbsent(gameID, id -> ConcurrentHashMap.newKeySet()).add(session);
    }


    public void remove(int gameID, Session session) {
        Set<Session> sessions = gameSessions.get(gameID);
        if (sessions != null) {
            sessions.remove(session);
        }
    }


    public void removeEverywhere(Session session) {
        for (Set<Session> sessions : gameSessions.values()) {
            sessions.remove(session);
        }
    }


    public void send(Session session, ServerMessage message) throws IOException {
        if (session.isOpen()) {
            session.getRemote().sendString(gson.toJson(message));
        }
    }


    public void broadcast(int gameID, ServerMessage message, Session exclude) throws IOException {
        for (Session session : gameSessions.getOrDefault(gameID, Set.of())) {
            if (!session.equals(exclude)) {
                send(session, message);
            }
        }
    }
}
