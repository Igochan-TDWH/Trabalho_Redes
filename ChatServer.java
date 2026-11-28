import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.util.*;

public class ChatServer
{
  // Estados possíveis de um cliente
  enum State { INIT, OUTSIDE, INSIDE }

  // Informação de estado associada a cada cliente
  static class Client {
    SocketChannel channel;
    SelectionKey key;
    // bytes recebidos que ainda não formam uma linha completa
    ByteArrayOutputStream pending = new ByteArrayOutputStream();
    String nick = null;
    String room = null;
    State state = State.INIT;
    boolean closed = false;

    Client( SocketChannel channel ) {
      this.channel = channel;
    }
  }

  // A pre-allocated buffer for the received data
  static private final ByteBuffer buffer = ByteBuffer.allocate( 16384 );

  // Texto em UTF-8
  static private final Charset charset = StandardCharsets.UTF_8;

  // nick -> cliente
  static private final Map<String, Client> nicks = new HashMap<>();
  // sala -> clientes nessa sala
  static private final Map<String, Set<Client>> rooms = new HashMap<>();


  static public void main( String args[] ) throws Exception {
    // Parse port from command line
    int port = Integer.parseInt( args[0] );

    try {
      // Instead of creating a ServerSocket, create a ServerSocketChannel
      ServerSocketChannel ssc = ServerSocketChannel.open();

      // Set it to non-blocking, so we can use select
      ssc.configureBlocking( false );

      // Get the Socket connected to this channel, and bind it to the
      // listening port
      ServerSocket ss = ssc.socket();
      InetSocketAddress isa = new InetSocketAddress( port );
      ss.bind( isa );

      // Create a new Selector for selecting
      Selector selector = Selector.open();

      // Register the ServerSocketChannel, so we can listen for incoming
      // connections
      ssc.register( selector, SelectionKey.OP_ACCEPT );
      System.out.println( "Listening on port "+port );

      while (true) {
        // See if we've had any activity -- either an incoming connection,
        // or incoming data on an existing connection
        int num = selector.select();

        // If we don't have any activity, loop around and wait again
        if (num == 0) {
          continue;
        }

        // Get the keys corresponding to the activity that has been
        // detected, and process them one by one
        Set<SelectionKey> keys = selector.selectedKeys();
        Iterator<SelectionKey> it = keys.iterator();
        while (it.hasNext()) {
          // Get a key representing one of bits of I/O activity
          SelectionKey key = it.next();

          // A chave pode ter sido cancelada ao processar outra chave
          // (ex.: falha ao enviar para este cliente)
          if (!key.isValid()) {
            continue;
          }

          // What kind of activity is it?
          if (key.isAcceptable()) {

            // It's an incoming connection.  Register this socket with
            // the Selector so we can listen for input on it
            SocketChannel sc = ssc.accept();
            if (sc == null) {
              continue;
            }
            System.out.println( "Got connection from "+sc.socket() );

            // Make sure to make it non-blocking, so we can use a selector
            // on it.
            sc.configureBlocking( false );

            // Register it with the selector, for reading, and attach the
            // client state to the key
            Client client = new Client( sc );
            client.key = sc.register( selector, SelectionKey.OP_READ, client );

          } else if (key.isReadable()) {

            Client client = (Client)key.attachment();

            try {
              processInput( client );
            } catch( IOException ie ) {
              // On exception, the client is gone
              disconnect( client );
            }
          }
        }

        // We remove the selected keys, because we've dealt with them.
        keys.clear();
      }
    } catch( IOException ie ) {
      System.err.println( ie );
    }
  }


  // Lê o que houver na socket, acumula-o no buffer do cliente e processa
  // cada linha completa
  static private void processInput( Client c ) throws IOException {
    buffer.clear();
    int n = c.channel.read( buffer );

    // Conexão fechada pelo cliente
    if (n == -1) {
      disconnect( c );
      return;
    }
    if (n == 0) {
      return;
    }

    buffer.flip();
    c.pending.write( buffer.array(), 0, buffer.limit() );

    // Processa as linhas completas
    byte[] data = c.pending.toByteArray();
    int start = 0;
    for (int i = 0; i < data.length && !c.closed; i++) {
      if (data[i] == '\n') {
        int end = i;
        if (end > start && data[end-1] == '\r') {
          end--;
        }
        String line = new String( data, start, end-start, charset );
        start = i+1;
        handleLine( c, line );
      }
    }

    if (c.closed) {
      return;
    }

    // Guarda o resto (mensagem parcial) para a próxima leitura
    c.pending.reset();
    c.pending.write( data, start, data.length-start );
  }


  // Interpreta uma linha (comando ou mensagem simples)
  static void handleLine( Client c, String line ) {
    if (line.startsWith( "//" )) {
      handleMessage( c, line.substring( 1 ) );
    } else if (line.startsWith( "/" )) {
      handleCommand( c, line );
    } else {
      handleMessage( c, line );
    }
  }


  static private void handleCommand( Client c, String line ) {
    String[] parts = line.trim().split( " +" );
    String cmd = parts[0];

    if (cmd.equals( "/nick" ) && parts.length == 2) {
      cmdNick( c, parts[1] );
    } else if (cmd.equals( "/join" ) && parts.length == 2) {
      cmdJoin( c, parts[1] );
    } else if (cmd.equals( "/leave" ) && parts.length == 1) {
      cmdLeave( c );
    } else if (cmd.equals( "/bye" ) && parts.length == 1) {
      cmdBye( c );
    } else if (cmd.equals( "/priv" )) {
      cmdPriv( c, line );
    } else {
      send( c, "ERROR" );
    }
  }


  static private void cmdBye( Client c ) {
    send( c, "BYE" );
    disconnect( c );
  }


  // /priv nome mensagem -- a mensagem é o resto da linha após o nome
  static private void cmdPriv( Client c, String line ) {
    java.util.regex.Matcher m =
      java.util.regex.Pattern.compile( "^/priv +(\\S+) (.+)$" ).matcher( line.replaceFirst( "^ +", "" ) );
    if (c.state == State.INIT || !m.matches()) {
      send( c, "ERROR" );
      return;
    }
    Client dest = nicks.get( m.group( 1 ) );
    if (dest == null) {
      send( c, "ERROR" );
      return;
    }
    send( c, "OK" );
    send( dest, "PRIVATE "+c.nick+" "+m.group( 2 ) );
  }


  static private void cmdJoin( Client c, String room ) {
    if (c.state == State.INIT) {
      send( c, "ERROR" );
      return;
    }
    if (c.state == State.INSIDE && room.equals( c.room )) {
      // já está nesta sala: nada muda
      send( c, "OK" );
      return;
    }

    send( c, "OK" );
    if (c.closed) {
      return;
    }
    if (c.state == State.INSIDE) {
      leaveRoom( c );
    }
    Set<Client> members = rooms.get( room );
    if (members == null) {
      members = new LinkedHashSet<>();
      rooms.put( room, members );
    }
    members.add( c );
    c.room = room;
    c.state = State.INSIDE;
    sendToRoom( room, c, "JOINED "+c.nick );
  }


  static private void cmdLeave( Client c ) {
    if (c.state != State.INSIDE) {
      send( c, "ERROR" );
      return;
    }
    send( c, "OK" );
    if (c.closed) {
      return;
    }
    leaveRoom( c );
    c.state = State.OUTSIDE;
  }


  // Retira o cliente da sala em que está e avisa os restantes
  static void leaveRoom( Client c ) {
    String room = c.room;
    Set<Client> members = rooms.get( room );
    if (members != null) {
      members.remove( c );
      if (members.isEmpty()) {
        rooms.remove( room );
      }
    }
    c.room = null;
    sendToRoom( room, c, "LEFT "+c.nick );
  }


  static private void cmdNick( Client c, String name ) {
    Client owner = nicks.get( name );
    if (owner != null && owner != c) {
      send( c, "ERROR" );
      return;
    }
    if (owner == c) {
      // já tem este nome: nada muda
      send( c, "OK" );
      return;
    }

    // responde primeiro; se o cliente morreu entretanto, não muda nada
    send( c, "OK" );
    if (c.closed) {
      return;
    }
    String old = c.nick;
    if (old != null) {
      nicks.remove( old );
    }
    nicks.put( name, c );
    c.nick = name;
    if (c.state == State.INIT) {
      c.state = State.OUTSIDE;
    }
    if (c.state == State.INSIDE) {
      sendToRoom( c.room, c, "NEWNICK "+old+" "+name );
    }
  }


  // Mensagem simples (já sem o carácter de escape)
  static private void handleMessage( Client c, String text ) {
    if (c.state != State.INSIDE) {
      send( c, "ERROR" );
      return;
    }
    sendToRoom( c.room, null, "MESSAGE "+c.nick+" "+text );
  }


  // Envia a mensagem msg ao cliente sala
  static void sendToRoom( String room, Client except, String msg ) {
    Set<Client> members = rooms.get( room );
    if (members == null) {
      return;
    }
    // cópia, porque um envio falhado pode remover o cliente da sala
    for (Client o : new ArrayList<>( members )) {
      if (o != except) {
        send( o, msg );
      }
    }
  }


  // Envia uma mensagem (uma linha) a um cliente
  static void send( Client c, String msg ) {
    if (c.closed) {
      return;
    }
    ByteBuffer out = charset.encode( msg + "\n" );
    try {
      while (out.hasRemaining()) {
        c.channel.write( out );
      }
    } catch( IOException ie ) {
      disconnect( c );
    }
  }


  // Remove o cliente do servidor e fecha a conexão
  static void disconnect( Client c ) {
    if (c.closed) {
      return;
    }
    c.closed = true;

    if (c.state == State.INSIDE) {
      leaveRoom( c );
    }
    if (c.nick != null) {
      nicks.remove( c.nick );
    }

    if (c.key != null) {
      c.key.cancel();
    }
    try {
      System.out.println( "Closing connection to "+c.channel.socket() );
      c.channel.close();
    } catch( IOException ie ) {
      System.err.println( "Error closing socket: "+ie );
    }
  }
}
