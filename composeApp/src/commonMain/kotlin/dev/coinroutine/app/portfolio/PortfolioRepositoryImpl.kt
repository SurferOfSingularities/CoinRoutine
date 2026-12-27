package dev.coinroutine.app.portfolio

import androidx.sqlite.SQLiteException
import dev.coinroutine.app.coins.domain.api.CoinsRemoteDataSource
import dev.coinroutine.app.core.domain.DataError
import dev.coinroutine.app.core.domain.EmptyResult
import dev.coinroutine.app.core.domain.Result
import dev.coinroutine.app.core.domain.onError
import dev.coinroutine.app.core.domain.onSuccess
import dev.coinroutine.app.portfolio.data.local.BalanceDao
import dev.coinroutine.app.portfolio.data.local.PortfolioDao
import dev.coinroutine.app.portfolio.data.local.UserBalanceEntity
import dev.coinroutine.app.portfolio.data.mapper.toPortfolioCoinEntity
import dev.coinroutine.app.portfolio.data.mapper.toPortfolioCoinModel
import dev.coinroutine.app.portfolio.domain.PortfolioCoinModel
import dev.coinroutine.app.portfolio.domain.PortfolioRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlin.collections.emptyList

class PortfolioRepositoryImpl(
    private val portfolioDao: PortfolioDao,
    private val balanceDao: BalanceDao,
    private val coinsRemoteDataSource: CoinsRemoteDataSource
) : PortfolioRepository {

    override suspend fun initialiseBalance() {
        val currentBalance = balanceDao.getCashBalance()
        if (currentBalance == null) {
            balanceDao.insertBalance(
                UserBalanceEntity(
                    cashBalance = 10000.0
                )
            )
        }
    }

    override fun getPortfolioCoinsFlow(): Flow<Result<List<PortfolioCoinModel>, DataError.Remote>> {
        return portfolioDao.getAllOwnedCoins().flatMapLatest { coinEntities ->
            if (coinEntities.isEmpty()) {
                flow {
                    emit(Result.Success(emptyList()))
                }
            } else {
                flow {
                    coinsRemoteDataSource.getListOfCoins()
                        .onError { error ->
                            emit(Result.Error(error))
                        }
                        .onSuccess { coinsDto ->
                            val portfolioCoins = coinEntities.mapNotNull { coinEntity ->
                                val coin = coinsDto.data.coins.find { it.uuid == coinEntity.coinId }
                                coin?.let {
                                    coinEntity.toPortfolioCoinModel(it.price)
                                }
                            }
                            emit(Result.Success(portfolioCoins))
                        }
                }.catch {
                    emit(Result.Error(DataError.Remote.UNKNOWN))
                }
            }
        }
    }

    override suspend fun getPortfolioCoin(coinId: String): Result<PortfolioCoinModel?, DataError.Remote> {
        coinsRemoteDataSource.getCoinById(coinId)
            .onError {
                return Result.Error(it)
            }
            .onSuccess {
                val coinEntity = portfolioDao.getCoinById(coinId)
                return if (coinEntity != null)
                    Result.Success(coinEntity.toPortfolioCoinModel(it.data.coin.price))
                else
                    Result.Success(null)
            }
        return Result.Error(DataError.Remote.UNKNOWN)
    }

    override suspend fun savePortfolioCoin(portfolioCoinModel: PortfolioCoinModel): EmptyResult<DataError.Local> {
       try {
           portfolioDao.insert(portfolioCoinModel.toPortfolioCoinEntity())
           return Result.EmptySuccess
       } catch (e: SQLiteException) {
           return Result.Error(DataError.Local.DISK_FULL)
       }
    }

    override suspend fun removeCoinFromPortfolio(coinInd: String) {
        portfolioDao.deletePortfolioItem(coinInd)
    }

    override fun calculateTotalPortfolioValue(): Flow<Result<Double, DataError.Remote>> {
        return portfolioDao.getAllOwnedCoins().flatMapLatest { portfolioCoins ->
            flow {
                if (portfolioCoins.isEmpty())
                    emit(Result.Success(0.0))
                else {
                    val apiResult = coinsRemoteDataSource.getListOfCoins()

                    apiResult
                        .onSuccess { coinsDto ->
                            val totalValue = portfolioCoins.sumOf { ownedCoin ->
                                val coinPrice = coinsDto.data.coins.find { it.uuid == ownedCoin.coinId }?.price ?: 0.0
                                ownedCoin.amountOwned * coinPrice
                            }
                            emit(Result.Success(totalValue))
                        }
                        .onError { error ->
                        emit(Result.Error(error))
                    }
                }
            }.catch {
                emit(Result.Error(DataError.Remote.UNKNOWN))
            }
        }
    }

    override fun totalBalanceFlow(): Flow<Result<Double, DataError.Remote>> {
        return combine(calculateTotalPortfolioValue(), cashBalanceFlow()) { totalPortfolioValue, cashBalance ->
            when (totalPortfolioValue) {
                is Result.Success -> Result.Success(totalPortfolioValue.data + cashBalance)
                is Result.Error -> totalPortfolioValue
            }
        }
    }

    override fun cashBalanceFlow(): Flow<Double> {
        return flow { emit(balanceDao.getCashBalance() ?: 10000.0) }
    }

    override suspend fun updateCashBalance(newBalance: Double) {
        TODO("Not yet implemented")
    }
}