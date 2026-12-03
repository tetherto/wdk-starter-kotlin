// The wallets this app's worklet is built with. The keys are the network names the app passes
// to WdkCore ("sepolia", "bitcoin").
module.exports = {
  networks: {
    sepolia: { package: '@tetherto/wdk-wallet-evm' },
    bitcoin: { package: '@tetherto/wdk-wallet-btc' }
  }
}
