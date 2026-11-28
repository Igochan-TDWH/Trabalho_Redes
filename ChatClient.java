import java.io.*;
import java.net.*;
import java.util.*;
import java.awt.*;
import java.awt.event.*;
import javax.swing.*;


public class ChatClient {

    // Variáveis relacionadas com a interface gráfica --- * NÃO MODIFICAR *
    JFrame frame = new JFrame("Chat Client");
    private JTextField chatBox = new JTextField();
    private JTextArea chatArea = new JTextArea();
    // --- Fim das variáveis relacionadas coma interface gráfica

    // Se for necessário adicionar variáveis ao objecto ChatClient, devem
    // ser colocadas aqui
    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    // último comando enviado, para dar contexto às respostas OK/ERROR
    private volatile String lastCommand = null;

    // Comandos do protocolo (enviados sem escape)
    private static final Set<String> COMMANDS = new HashSet<>(
        Arrays.asList("/nick", "/join", "/leave", "/bye", "/priv"));


    // Aplica o escape: mensagens começadas por '/' que não sejam comandos
    // conhecidos levam uma '/' extra
    static String escapeOutgoing(String msg) {
        if (msg.startsWith("/") && !COMMANDS.contains(msg.split(" ", 2)[0])) {
            return "/" + msg;
        }
        return msg;
    }


    // Converte uma mensagem do servidor num texto amigável
    static String format(String line, String lastCommand) {
        String[] p = line.split(" ", 3);
        switch (p[0]) {
            case "MESSAGE":
                if (p.length == 3) return p[1] + ": " + p[2];
                if (p.length == 2) return p[1] + ": ";
                break;
            case "PRIVATE":
                if (p.length == 3) return "[privado] " + p[1] + ": " + p[2];
                if (p.length == 2) return "[privado] " + p[1] + ": ";
                break;
            case "NEWNICK":
                if (p.length == 3) return p[1] + " mudou de nome para " + p[2];
                break;
            case "JOINED":
                if (p.length == 2) return p[1] + " entrou na sala";
                break;
            case "LEFT":
                if (p.length == 2) return p[1] + " saiu da sala";
                break;
            case "BYE":
                if (p.length == 1) return "Até à próxima!";
                break;
            case "OK":
                if (p.length == 1) return formatOk(lastCommand);
                break;
            case "ERROR":
                if (p.length == 1) return formatError(lastCommand);
                break;
        }
        return line;
    }


    private static String[] commandParts(String cmd) {
        return cmd == null ? new String[] { "" } : cmd.trim().split(" +", 3);
    }


    private static String formatOk(String cmd) {
        String[] c = commandParts(cmd);
        switch (c[0]) {
            case "/nick":
                if (c.length > 1) return "O teu nome é agora " + c[1];
                break;
            case "/join":
                if (c.length > 1) return "Entraste na sala " + c[1];
                break;
            case "/leave":
                return "Saíste da sala";
            case "/priv":
                if (c.length > 1) return "Mensagem privada enviada a " + c[1];
                break;
        }
        return "Comando executado com sucesso";
    }


    private static String formatError(String cmd) {
        String[] c = commandParts(cmd);
        switch (c[0]) {
            case "/nick":
                return "Erro: nome indisponível ou inválido";
            case "/join":
                return "Erro: não foi possível entrar na sala (escolhe primeiro um nome com /nick)";
            case "/leave":
                return "Erro: não estás em nenhuma sala";
            case "/priv":
                return "Erro: utilizador inexistente ou mensagem inválida";
        }
        return "Erro: comando inválido ou não estás numa sala";
    }


    // Método a usar para acrescentar uma string à caixa de texto
    // * NÃO MODIFICAR *
    public void printMessage(final String message) {
        chatArea.append(message);
    }

    
    // Construtor
    public ChatClient(String server, int port) throws IOException {

        // Inicialização da interface gráfica --- * NÃO MODIFICAR *
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        JPanel panel = new JPanel();
        panel.setLayout(new BorderLayout());
        panel.add(chatBox);
        frame.setLayout(new BorderLayout());
        frame.add(panel, BorderLayout.SOUTH);
        frame.add(new JScrollPane(chatArea), BorderLayout.CENTER);
        frame.setSize(500, 300);
        frame.setVisible(true);
        chatArea.setEditable(false);
        chatBox.setEditable(true);
        chatBox.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                try {
                    newMessage(chatBox.getText());
                } catch (IOException ex) {
                } finally {
                    chatBox.setText("");
                }
            }
        });
        frame.addWindowListener(new WindowAdapter() {
            public void windowOpened(WindowEvent e) {
                chatBox.requestFocusInWindow();
            }
        });
        // --- Fim da inicialização da interface gráfica

        // Se for necessário adicionar código de inicialização ao
        // construtor, deve ser colocado aqui
        socket = new Socket(server, port);
        in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
        out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), "UTF-8"));
    }


    // Método invocado sempre que o utilizador insere uma mensagem
    // na caixa de entrada
    public void newMessage(String message) throws IOException {
        // PREENCHER AQUI com código que envia a mensagem ao servidor
        if (message.isEmpty()) {
            return;
        }
        String toSend = escapeOutgoing(message);
        if (toSend.equals(message) && message.startsWith("/")) {
            lastCommand = message;
        } else {
            lastCommand = null;
        }
        out.print(toSend + "\n");
        out.flush();
    }


    // Método principal do objecto
    public void run() throws IOException {
        // PREENCHER AQUI
        // Segunda thread: recebe mensagens do servidor enquanto a thread da
        // interface gráfica espera pelo que o utilizador escreve
        Thread receiver = new Thread(new Runnable() {
            public void run() {
                try {
                    String line;
                    while ((line = in.readLine()) != null) {
                        printMessage(format(line, lastCommand) + "\n");
                        if (line.equals("BYE")) {
                            break;
                        }
                    }
                    if (line == null) {
                        printMessage("Ligação terminada pelo servidor.\n");
                    }
                } catch (IOException e) {
                    printMessage("Erro na ligação: " + e.getMessage() + "\n");
                }
                try {
                    socket.close();
                } catch (IOException e) {
                }
                // deixa o utilizador ver a última mensagem antes de fechar
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                }
                System.exit(0);
            }
        });
        receiver.start();
    }
    

    // Instancia o ChatClient e arranca-o invocando o seu método run()
    // * NÃO MODIFICAR *
    public static void main(String[] args) throws IOException {
        ChatClient client = new ChatClient(args[0], Integer.parseInt(args[1]));
        client.run();
    }

}
