# CorteLab — ragdoll e lesões (Forge 52 / Minecraft 1.21.1)

## Compilar (JDK 21 e internet)
    ./gradlew physicsTest   # testes do motor
    ./gradlew build         # jar em build/libs
    ./gradlew runClient     # abre o jogo
No Windows use `gradlew.bat`. O workflow em `.github/workflows` compila no GitHub.

**Estado:** o pacote `physics` foi compilado e testado. A camada Forge foi escrita
conferindo parte das assinaturas nos fontes do Forge 1.21.1, mas esta versão NÃO foi compilada nem jogada.

## Controles
| Ação | Como |
|---|---|
| Agarrar (vivo ou morto) | segurar **G** com a mão vazia, mirando na parte |
| Pregar num bloco | enquanto segura, botão de usar mirando o bloco |
| Puxar e arrancar | segurar **R** enquanto agarra (preso no bloco arranca mais rápido) |
| Derrubar | **H** |
| Hematoma / corte / machadada | soco / espada / machado |

Comandos (permissão 2): `derrubar <alvos>`, `curar <alvos>`, `explode <força>`, `clear`, `debug`, `gore`,
`quality <4-20>`, todos depois de `/cortelab`.

## Lesões
Cada região (cabeça, tronco, braços, pernas) tem resistência de osso e de carne, escalada pela vida
máxima da criatura. Uma perna quebrada ou arrancada: manca. As duas: só se arrasta. Braço: fraqueza. Cérebro: náusea e cegueira.
Pulmão: lentidão. Coração, fígado e membros arrancados: sangramento. Jogadores só são agarrados com PvP.

## Comportamento
Mobs feridos ou que veem a cena falam (frases prontas, escolhidas por regras), sentem medo e fogem.
Monstros só fogem quando muito feridos ou apavorados. O HUD mostra as suas fraturas e órgãos lesionados.

## Limitações
- Lesões em vivos são decididas pelo servidor; golpes e puxões em cadáveres são locais.
- A divisão em cabeça/braços/pernas é estimada pela geometria: em aranhas e outros formatos pode errar.
- Criatura de pé sem um braço usa uma pose simples, sem a animação original.
- Modelos sem cubos continuam normais; o Ender Dragon não é ocultado.
- Hematomas em criaturas de pé não acompanham o movimento dos membros.
