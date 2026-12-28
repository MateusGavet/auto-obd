# Auto OBD

App Android de telemetria veicular para **qualquer carro com OBD2** e
adaptador ELM327 Bluetooth (SPP). Nasceu numa Meriva Joy 1.4 flex 2010,
mas o perfil do veículo é configurável: nome, cilindrada e combustível
(gasolina, etanol, flex ou diesel) — o cálculo de consumo se ajusta. Grava rotas automaticamente — só com o
veículo conectado e motor ligado — e exporta tudo para análise de consumo e
dicas de pilotagem econômica.

## O que faz

- **Automação completa**: detecta o ELM327, conecta sozinho, começa a gravar
  quando o motor liga e encerra/envia quando desliga. Sem primeiro plano,
  sem envio manual. Nunca grava a pé ou de carona.
- **OBD máximo**: caça ao protocolo (ISO 9141-2, KWP2000, CAN) com
  inicialização lenta, catálogo completo de PIDs do modo 01 (~85: carga,
  MAP/MAF, borboleta/pedal, lambda, trims, avanço, temperaturas, EGR,
  torque, etanol %, nível de combustível…), dado bruto de qualquer PID
  suportado fora do catálogo e códigos de falha (DTC, modo 03) a cada rota.
- **Consumo**: cálculo por MAF/MAP com calibração, km/L instantâneo e da
  rota, litros, tempo parado no trânsito separado de estacionado.
- **Notificação persistente** estilo navegação com km/L ao vivo, L/h, rpm,
  velocidade e média da rota — só aparece com motor conectado e consumo
  registrando.
- **GPS bruto** máximo, sem suavização nem ponto inventado; arquivo cortado
  é marcado incompleto.
- **Envio automático** para o Google Drive (pasta de rotas no Drive, zip
  com CSVs) via popup nativo de contas do Play services — sem digitar ID.
  Canal alternativo: HTTP POST com token para `tools/receptor_rotas.py`
  rodando no PC via Tailscale.
- **Navegação**: ao buscar/navegar, pergunta toda vez Waze ou Google Maps.

## Estrutura

- `app/src/main/java/com/mateus/obdmeriva/`
  - `obd/` — cliente ELM327, catálogo de PIDs, cálculo de combustível
  - `service/` — serviço em segundo plano, máquina de estados da rota
  - `auto/` — automação, preferências, receptor de boot/Bluetooth
  - `data/` — banco local, exportador CSV/zip, fila de envio
  - `net/` — autenticação Drive e upload
  - `ui/` — telas (valores ao vivo, rotas, configurações)

## Segurança

- Nenhuma senha, token ou chave no código. Tokens ficam só no aparelho.
- O client ID OAuth vai cifrado (ofuscação) e só funciona com o pacote +
  assinatura deste app.
- A chave de assinatura **não** está neste repositório.

## Histórico

Ver [CHANGELOG.md](CHANGELOG.md) — da v0.1.0 à versão atual, com tudo que
foi feito em cada atualização.
