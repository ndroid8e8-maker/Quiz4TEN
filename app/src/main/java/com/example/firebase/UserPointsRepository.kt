package com.example.firebase

import android.content.Context
import androidx.annotation.Keep
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val mobileNumber: String = "",
    val points: Long = 0L,
    val totalEarnedPoints: Long = 0L,
    val totalSpentPoints: Long = 0L,
    val quizzesCompleted: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PointTransaction(
    @DocumentId val id: String = "",
    val userId: String = "",
    val type: String = "EARN_QUIZ",
    val amount: Long = 0L,
    val balanceAfter: Long = 0L,
    val description: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class SubmittedQuestion(
    @DocumentId val id: String = "",
    val userId: String = "",
    val subject: String = "",
    val question: String = "",
    val optionA: String = "",
    val optionB: String = "",
    val optionC: String = "",
    val optionD: String = "",
    val correctAnswer: String = "",
    val syncedToSheet: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

class UserPointsRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    companion object {
        const val POINTS_PER_CORRECT_ANSWER = 1L
        const val COST_PDF_UPLOAD = 100L
        const val COST_ADD_QUESTION = 10L
        private val MOBILE_REGEX = Regex("^\\+?[0-9]{10,15}$")

        fun normalizeMobileNumber(raw: String): String {
            val trimmed = raw.trim()
            val hasPlus = trimmed.startsWith("+")
            val digitsOnly = trimmed.filter { it.isDigit() }
            return if (hasPlus) "+$digitsOnly" else digitsOnly
        }

        fun isValidMobileNumber(raw: String): Boolean {
            return MOBILE_REGEX.matches(normalizeMobileNumber(raw))
        }
    }

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeUserProfile(uid: String): Flow<UserProfile?> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(null)
            return@flow
        }
        val path = "users/$uid"
        emitAll(
            db.collection("users")
                .document(uid)
                .snapshots()
                .map { snapshot ->
                    if (!snapshot.exists()) null
                    else snapshot.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observePointTransactions(uid: String): Flow<List<PointTransaction>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/pointTransactions"
        emitAll(
            db.collection("users")
                .document(uid)
                .collection("pointTransactions")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(30)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(PointTransaction::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeSubmittedQuestions(uid: String): Flow<List<SubmittedQuestion>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/submittedQuestions"
        emitAll(
            db.collection("users")
                .document(uid)
                .collection("submittedQuestions")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(100)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(SubmittedQuestion::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun registerUser(displayName: String, mobileNumber: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val cleanName = displayName.trim()
            val normalizedMobile = normalizeMobileNumber(mobileNumber)
            require(cleanName.length in 2..30) { "Name must be between 2 and 30 characters." }
            require(MOBILE_REGEX.matches(normalizedMobile)) {
                "Enter a valid 10 to 15 digit mobile number."
            }

            val profileRef = db.collection("users").document(uid)
            docPath = profileRef.path
            val existingSnap = profileRef.get().await()
            if (existingSnap.exists()) {
                profileRef.update(
                    mapOf(
                        "displayName" to cleanName,
                        "mobileNumber" to normalizedMobile,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                val payload = mapOf(
                    "userId" to uid,
                    "displayName" to cleanName,
                    "mobileNumber" to normalizedMobile,
                    "points" to 0L,
                    "totalEarnedPoints" to 0L,
                    "totalSpentPoints" to 0L,
                    "quizzesCompleted" to 0L,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                profileRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Awards 1 point per correct answer in a completed quiz and logs an immutable ledger entry.
     */
    suspend fun earnQuizPoints(
        correctCount: Int,
        subject: String,
        totalQuestions: Int
    ): Result<Long> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val delta = (correctCount.coerceIn(0, 25)).toLong() * POINTS_PER_CORRECT_ANSWER
            val profileRef = db.collection("users").document(uid)
            val txRef = profileRef.collection("pointTransactions").document()
            docPath = profileRef.path

            val newBalance = db.runTransaction { tx ->
                val snap = tx.get(profileRef)
                if (!snap.exists()) {
                    throw IllegalStateException("Please complete registration before earning points.")
                }
                val currentPoints = snap.getLong("points") ?: 0L
                val currentEarned = snap.getLong("totalEarnedPoints") ?: 0L
                val currentQuizzes = snap.getLong("quizzesCompleted") ?: 0L
                val updatedBalance = currentPoints + delta

                tx.update(
                    profileRef,
                    mapOf(
                        "points" to updatedBalance,
                        "totalEarnedPoints" to (currentEarned + delta),
                        "quizzesCompleted" to (currentQuizzes + 1L),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                val desc = "$subject Quiz ($correctCount/$totalQuestions correct)".take(140)
                tx.set(
                    txRef,
                    mapOf(
                        "userId" to uid,
                        "type" to "EARN_QUIZ",
                        "amount" to delta,
                        "balanceAfter" to updatedBalance,
                        "description" to desc,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
                updatedBalance
            }.await()

            Result.success(newBalance)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Deducts 100 points atomically when converting and saving a PDF quiz.
     */
    suspend fun spendPointsForPdfUpload(sheetName: String): Result<Long> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val profileRef = db.collection("users").document(uid)
            val txRef = profileRef.collection("pointTransactions").document()
            docPath = profileRef.path

            val newBalance = db.runTransaction { tx ->
                val snap = tx.get(profileRef)
                if (!snap.exists()) {
                    throw IllegalStateException("Registration required before uploading PDFs.")
                }
                val currentPoints = snap.getLong("points") ?: 0L
                val currentSpent = snap.getLong("totalSpentPoints") ?: 0L
                if (currentPoints < COST_PDF_UPLOAD) {
                    throw IllegalStateException(
                        "You need $COST_PDF_UPLOAD points to upload a PDF (you have $currentPoints pts)."
                    )
                }
                val updatedBalance = currentPoints - COST_PDF_UPLOAD

                tx.update(
                    profileRef,
                    mapOf(
                        "points" to updatedBalance,
                        "totalSpentPoints" to (currentSpent + COST_PDF_UPLOAD),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                val desc = "Uploaded PDF Quiz: $sheetName".take(140)
                tx.set(
                    txRef,
                    mapOf(
                        "userId" to uid,
                        "type" to "SPEND_PDF_UPLOAD",
                        "amount" to -COST_PDF_UPLOAD,
                        "balanceAfter" to updatedBalance,
                        "description" to desc,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
                updatedBalance
            }.await()

            Result.success(newBalance)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Atomically deducts 10 points, logs the ledger transaction, and saves the submitted question.
     */
    suspend fun submitQuestionWithPoints(
        subject: String,
        question: String,
        optionA: String,
        optionB: String,
        optionC: String,
        optionD: String,
        correctAnswer: String
    ): Result<SubmittedQuestion> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/submittedQuestions"
        return try {
            val uid = requireUserId()
            val cleanSubject = subject.trim().take(60)
            val cleanQuestion = question.trim().take(400)
            val cleanA = optionA.trim().take(150)
            val cleanB = optionB.trim().take(150)
            val cleanC = optionC.trim().take(150)
            val cleanD = optionD.trim().take(150)
            val cleanCorrect = correctAnswer.trim().take(150)

            require(cleanSubject.isNotEmpty()) { "Select or enter a subject." }
            require(cleanQuestion.length >= 5) { "Question must be at least 5 characters long." }
            require(cleanA.isNotEmpty() && cleanB.isNotEmpty() && cleanC.isNotEmpty() && cleanD.isNotEmpty()) {
                "All four answer options (A, B, C, D) are required."
            }
            require(cleanCorrect in listOf(cleanA, cleanB, cleanC, cleanD)) {
                "Select one of the four options as the correct answer."
            }

            val profileRef = db.collection("users").document(uid)
            val txRef = profileRef.collection("pointTransactions").document()
            val questionRef = profileRef.collection("submittedQuestions").document()
            docPath = questionRef.path

            db.runTransaction { tx ->
                val snap = tx.get(profileRef)
                if (!snap.exists()) {
                    throw IllegalStateException("Registration required before adding questions.")
                }
                val currentPoints = snap.getLong("points") ?: 0L
                val currentSpent = snap.getLong("totalSpentPoints") ?: 0L
                if (currentPoints < COST_ADD_QUESTION) {
                    throw IllegalStateException(
                        "You need $COST_ADD_QUESTION points to add a question (you have $currentPoints pts)."
                    )
                }
                val updatedBalance = currentPoints - COST_ADD_QUESTION

                tx.update(
                    profileRef,
                    mapOf(
                        "points" to updatedBalance,
                        "totalSpentPoints" to (currentSpent + COST_ADD_QUESTION),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                val desc = "Added question to $cleanSubject".take(140)
                tx.set(
                    txRef,
                    mapOf(
                        "userId" to uid,
                        "type" to "SPEND_ADD_QUESTION",
                        "amount" to -COST_ADD_QUESTION,
                        "balanceAfter" to updatedBalance,
                        "description" to desc,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )

                tx.set(
                    questionRef,
                    mapOf(
                        "userId" to uid,
                        "subject" to cleanSubject,
                        "question" to cleanQuestion,
                        "optionA" to cleanA,
                        "optionB" to cleanB,
                        "optionC" to cleanC,
                        "optionD" to cleanD,
                        "correctAnswer" to cleanCorrect,
                        "syncedToSheet" to false,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()

            Result.success(
                SubmittedQuestion(
                    id = questionRef.id,
                    userId = uid,
                    subject = cleanSubject,
                    question = cleanQuestion,
                    optionA = cleanA,
                    optionB = cleanB,
                    optionC = cleanC,
                    optionD = cleanD,
                    correctAnswer = cleanCorrect,
                    syncedToSheet = false
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markSubmittedQuestionSynced(questionId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/submittedQuestions/$questionId"
        return try {
            val uid = requireUserId()
            require(questionId.isNotBlank()) { "Question ID must not be blank." }
            val ref = db.collection("users")
                .document(uid)
                .collection("submittedQuestions")
                .document(questionId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "syncedToSheet" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    /**
     * Permanently deletes the signed-in user's MODQuest account data (submitted questions +
     * profile document containing PII) and attempts to delete the Firebase Auth user record.
     */
    suspend fun deleteUserAccountData(): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val userRef = db.collection("users").document(uid)
            docPath = userRef.path

            // 1. Delete user-submitted questions subcollection documents
            val questionsSnap = userRef.collection("submittedQuestions").get().await()
            if (!questionsSnap.isEmpty) {
                val batch = db.batch()
                questionsSnap.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }

            // 2. Delete the private user profile document (displayName, mobileNumber, points)
            userRef.delete().await()

            // 3. Delete Firebase Auth account if recent login permits; ignore recent-login error
            //    because all Firestore PII has already been deleted and caller signs the user out.
            runCatching {
                auth.currentUser?.delete()?.await()
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
