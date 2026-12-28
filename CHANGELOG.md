# Histórico de versões — Auto OBD

## v0.6.0 — 28/12/2026
- App generalizado para veículos em geral: nome Auto OBD, perfil do
  veículo configurável (nome, cilindrada, combustível gasolina/etanol/
  flex/diesel) alimentando o cálculo de consumo. Textos sem amarra a um
  modelo específico; pacote interno mantido por compatibilidade OAuth.

## v0.5.2 — 28/12/2026
- Client ID OAuth cifrado no código (não fica legível); removido retorno
  OAuth antigo do manifesto. Repositório privado criado.

## v0.5.1 — 28/12/2026
- Notificação persistente estilo Maps/Spotify com km/L ao vivo, L/h, rpm,
  velocidade, média da rota e litros. Só aparece com motor conectado e
  consumo registrando; some ao encerrar a rota.

## v0.5.0 — 28/12/2026
- Gravação máxima de OBD para exportação e dicas de pilotagem/economia:
  catálogo expandido para ~85 PIDs do modo 01, dado bruto de PID suportado
  fora do catálogo e leitura de códigos de falha (DTC) a cada rota.
- Caça ao protocolo ELM327 (ISO 9141-2/KWP2000/CAN, timeout longo de
  inicialização) — corrige gravações em que só vinha a voltagem da bateria.

## v0.4.9 — 28/12/2026
- Ao navegar/buscar no app, pergunta toda vez: Waze ou Google Maps.
  Nunca abre o Maps no automático.

## v0.4.8 — 27/12/2026
- Login do Drive pelo popup nativo de contas do Play services, client ID
  embutido, sem digitar nada. App OAuth publicado em produção (sem
  expiração de 7 dias do modo de testes). Fila de rotas subiu para o Drive.

## v0.4.5–v0.4.7 — 27/12/2026
- Tentativas de seletor de contas (navegador/PKCE abandonados: conta errada,
  Erro 400 com client ID Android). Migração para o popup nativo.

## v0.4.1 — 27/12/2026
- Permissões pedidas por ação, retorno visível em todo botão (conectar não
  respondia — bug corrigido).

## v0.4.0 — 27/12/2026
- Automação completa pedida: sem primeiro plano, sem envio manual, grava
  só com o veículo/ELM327 conectado.

## v0.1.0–v0.3.x — dezembro/2026
- Base do app: conexão ELM327 SPP, leitura de PIDs, cálculo de consumo
  (MAF/MAP), GPS, banco local, exportação CSV/zip, fila de envio,
  receptor HTTP com token para o PC e telas de valores ao vivo/rotas.
