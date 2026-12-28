#!/usr/bin/env python3
"""Receptor de rotas do OBD Meriva (canal HTTP do envio automático).

Roda no PC do Mateus; o celular alcança pelo Tailscale (nada fica exposto
na internet pública) e autentica com token compartilhado. Cada pacote
(rota-<data>-s<id>.zip com viagens.csv/gps.csv/obd.csv) é salvo em
<inbox>/ e descompactado em <inbox>/<nome-sem-zip>/. Os pacotes são buscados
pacotes daqui via SSH/Tailscale e processa igual ao CSV manual.

Uso (Windows, no PC):
    set OBD_TOKEN=<token-que-voce-inventar>
    python receptor_rotas.py [porta=8765] [pasta=inbox-rotas]

No app: Configurar envio -> URL http://<IP-Tailscale-do-PC>:8765/rota
e o mesmo token. Deixe o Tailscale ligado no celular e no PC.
"""
import os
import re
import sys
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

TOKEN = os.environ.get("OBD_TOKEN", "")
PORTA = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
INBOX = Path(sys.argv[2] if len(sys.argv) > 2 else "inbox-rotas")
INBOX.mkdir(parents=True, exist_ok=True)
NOME_OK = re.compile(r"^rota-\d{8}-\d{6}-s\d+\.zip$")


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/rota":
            return self._resp(404, "nao encontrado")
        if not TOKEN or self.headers.get("Authorization") != f"Bearer {TOKEN}":
            return self._resp(401, "token invalido")
        tipo = self.headers.get("Content-Type", "")
        m = re.search(r"boundary=(.+)$", tipo)
        if not m:
            return self._resp(400, "multipart esperado")
        boundary = m.group(1).strip().encode()
        corpo = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        nome, dados = self._extrair(corpo, boundary)
        if not nome or not NOME_OK.match(nome) or not dados:
            return self._resp(400, "pacote invalido")
        destino = INBOX / nome
        destino.write_bytes(dados)
        try:
            with zipfile.ZipFile(destino) as z:
                membros = [n for n in z.namelist()
                           if n in ("viagens.csv", "gps.csv", "obd.csv")]
                if len(membros) != 3:
                    raise ValueError("csvs faltando")
                pasta = INBOX / destino.stem
                pasta.mkdir(exist_ok=True)
                z.extractall(pasta, members=membros)
        except Exception as e:  # pacote corrompido: guarda o zip, avisa erro
            return self._resp(422, f"zip invalido: {e}")
        print(f"recebido: {nome} ({len(dados)} bytes)", flush=True)
        return self._resp(200, "ok")

    @staticmethod
    def _extrair(corpo: bytes, boundary: bytes):
        for parte in corpo.split(b"--" + boundary):
            if b'name="pacote"' not in parte:
                continue
            cab, _, dados = parte.partition(b"\r\n\r\n")
            m = re.search(rb'filename="([^"]+)"', cab)
            if not m:
                return None, None
            return m.group(1).decode(), dados.rstrip(b"\r\n")
        return None, None

    def _resp(self, codigo, texto):
        b = texto.encode()
        self.send_response(codigo)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    if not TOKEN:
        sys.exit("Defina OBD_TOKEN antes de rodar (token inventado por voce).")
    print(f"receptor de rotas na porta {PORTA}, inbox={INBOX.resolve()}")
    ThreadingHTTPServer(("0.0.0.0", PORTA), Handler).serve_forever()
