# Radar BT: achar fone Bluetooth perdido

App Android sem anúncios que mede a força do sinal (RSSI) de um fone Bluetooth e mostra se você está chegando mais perto ou se afastando. Feito para achar um **Xiaomi Buds 6 Pro**, mas funciona com qualquer dispositivo Bluetooth.

## ⬇️ Baixar o APK

**[Baixar RadarBT.apk (última versão)](https://github.com/renanctdev/radar-bt/releases/latest/download/RadarBT.apk)**

No celular: abra o link, baixe e toque no arquivo. Se pedir, autorize "instalar apps desconhecidos" para o navegador.

## Como usar

1. Abra o app, aceite as permissões (Dispositivos próximos + Localização) e **ligue a Localização**.
2. O app já escolhe sozinho o fone que estiver conectado. Se não escolher, toque nele na lista.
3. Ande devagar e siga o **▲ ESQUENTANDO**. O celular vibra mais rápido quanto mais perto você está.
   - de -40 a -55 dBm: muito perto (0 a 2 m)
   - de -60 a -70 dBm: mesmo ambiente
   - de -80 a -95 dBm: longe ou atrás de parede
4. Gire o corpo 360° bem devagar. Seu corpo bloqueia o sinal, então onde ele fica **mais fraco**, o fone está **atrás de você**.
5. Quando chegar perto, toque em **SIRENE NO FONE**. O volume vai pro máximo e toca um som agudo e saturado, bem mais alto que o bipe do app da Xiaomi. Se perdeu só um lado, use **Lado: Esquerdo/Direito**. O som **Bipes** é mais fácil de localizar de ouvido.

### Se o fone aparece CONECTADO mas o medidor fica em "--"

Nem todo Android entrega o sinal de um fone clássico já conectado. Quando isso acontece:

- Mude para **Filtro: Fones** e procure na lista itens com as tags **XIAOMI**, **FASTPAIR** ou com "Buds" no nome. Toque neles para rastrear. Cada lado do fone pode aparecer como um item separado.
- Se não aparecer nada, vá no Bluetooth do celular e **desconecte** o fone, sem esquecer o pareamento. Desconectado, ele costuma voltar a anunciar por BLE e aparece no radar.
- Ligue **Clássico: SIM** para usar a busca Bluetooth clássica.
- Se aparecer **"ALVO DESCONECTOU"**, você saiu do alcance (uns 10 a 20 m). Volte até ele reconectar: o fone está dentro desse raio.

## Como funciona

- **GATT `readRemoteRssi`** direto no fone pareado, testando os transportes BR/EDR, LE e AUTO (leitura ao vivo, cerca de 3 vezes por segundo, quando o fone aceita).
- **Scan BLE contínuo** em baixa latência, com anúncios estendidos. Reconhece aparelhos Xiaomi pelo ID de fabricante `0x038F` e pelo serviço `FE95`, e o Google Fast Pair pelo serviço `FE2C`.
- **Busca clássica** (opcional), que lê o RSSI de dispositivos visíveis.
- Monitora conexão e desconexão do fone (A2DP/HFP) como indicador de alcance.

O APK é compilado automaticamente pelo GitHub Actions a cada push e publicado em [Releases](https://github.com/renanctdev/radar-bt/releases).
