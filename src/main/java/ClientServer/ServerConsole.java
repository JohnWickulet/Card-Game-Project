package ClientServer;

import java.io.*;

import ClientServer.common.ChatIF;
import ClientServer.ocsf.server.*;


public class ServerConsole implements ChatIF {
    EchoServer server;

    public ServerConsole(EchoServer server)
    {
        this.server = server;
    }

    public void display(String message)
    {
        System.out.println("> " + message);
    }

    public void accept() {
        try {
            BufferedReader fromConsole =
                    new BufferedReader(new InputStreamReader(System.in));
            String message;

            while (true) {
                message = fromConsole.readLine();
                server.sendToAllClients("SERVER MSG> " + message);
                display(message);
                server.handleMessageFromServerUI(message);
            }
        } catch (Exception ex) {
            System.out.println
                    ("Unexpected error while reading from console!");
        }
    }
}
