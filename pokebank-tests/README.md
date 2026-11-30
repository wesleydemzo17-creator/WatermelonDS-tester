# Testes do PokeBank no fork

Teste das funcoes nativas (DNS, portas 80/8080, patch NoSSL), roda no PC:

```sh
g++ -std=c++20 -Wall -Wextra -I app/src/main/cpp/pokebank -I melonDS-android-lib/src \
    pokebank-tests/native_test.cpp app/src/main/cpp/pokebank/PokeBankCore.cpp -o /tmp/pb && /tmp/pb
```

O servidor WFC (Kotlin, `app/src/main/java/br/pokebank/wfc`) e testado no projeto PokeBank
(branch `pokebank` do repositorio Tester), com dois "DS" simulados.
