package com.example.firebase;

import android.Manifest;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.Data;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.example.firebase.models.Movie;
import com.example.firebase.models.Ticket;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.QueryDocumentSnapshot;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class MainActivity extends AppCompatActivity implements MovieAdapter.OnMovieClickListener {

    private static final String TAG = "MainActivity";
    private RecyclerView rvMovies;
    private MovieAdapter adapter;
    private List<Movie> movieList;
    private FirebaseFirestore db;
    private FirebaseAuth mAuth;
    private FloatingActionButton fabLogout;

    private final ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (isGranted) {
                    Log.d(TAG, "Notification permission granted");
                } else {
                    Toast.makeText(this, "Permission denied. You won't see alerts.", Toast.LENGTH_SHORT).show();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        createNotificationChannel();
        checkNotificationPermission();

        db = FirebaseFirestore.getInstance();
        mAuth = FirebaseAuth.getInstance();

        rvMovies = findViewById(R.id.rvMovies);
        fabLogout = findViewById(R.id.fabLogout);

        movieList = new ArrayList<>();
        adapter = new MovieAdapter(movieList, this);

        rvMovies.setLayoutManager(new LinearLayoutManager(this));
        rvMovies.setAdapter(adapter);

        fabLogout.setOnClickListener(v -> {
            mAuth.signOut();
            startActivity(new Intent(MainActivity.this, LoginActivity.class));
            finish();
        });

        loadMovies();
    }

    private void checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
    }

    private void loadMovies() {
        db.collection("movies")
                .get()
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful() && task.getResult() != null) {
                        movieList.clear();
                        for (QueryDocumentSnapshot document : task.getResult()) {
                            Movie movie = document.toObject(Movie.class);
                            movie.setId(document.getId());
                            movieList.add(movie);
                        }
                        adapter.notifyDataSetChanged();
                    }
                });
    }

    @Override
    public void onBookClick(Movie movie) {
        showBookingDialog(movie);
    }

    private void showBookingDialog(Movie movie) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_booking, null);
        
        Spinner spTime = view.findViewById(R.id.spTime);
        Spinner spSeat = view.findViewById(R.id.spSeat);

        String[] times = {"10:00", "14:00", "18:00", "22:00"};
        String[] seats = {"A1", "A2", "B1", "B2", "C5"};

        spTime.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, times));
        spSeat.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, seats));

        builder.setView(view)
                .setTitle("Book Ticket: " + movie.getTitle())
                .setPositiveButton("Confirm", (dialog, which) -> {
                    saveTicket(movie, spTime.getSelectedItem().toString(), spSeat.getSelectedItem().toString());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void saveTicket(Movie movie, String time, String seat) {
        if (mAuth.getCurrentUser() == null) return;

        Calendar cal = Calendar.getInstance();
        String[] hm = time.split(":");
        cal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(hm[0]));
        cal.set(Calendar.MINUTE, Integer.parseInt(hm[1]));
        Date showDate = cal.getTime();

        Ticket ticket = new Ticket(null, mAuth.getCurrentUser().getUid(), "show_1", movie.getTitle(), "CGV Cinema", showDate, seat, 150000);

        db.collection("tickets").add(ticket).addOnSuccessListener(ref -> {
            Toast.makeText(this, "Ticket Booked! Reminder set.", Toast.LENGTH_LONG).show();
            scheduleNotification(movie.getTitle(), showDate);
        }).addOnFailureListener(e -> {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        });
    }

    private void scheduleNotification(String movieTitle, Date showtime) {
        // Tính toán khoảng cách thời gian đến suất chiếu trừ đi 2 giờ
        long showtimeMillis = showtime.getTime();
        long currentTimeMillis = System.currentTimeMillis();
        long twoHoursInMillis = TimeUnit.HOURS.toMillis(2);
        
        long delay = (showtimeMillis - currentTimeMillis) - twoHoursInMillis;

        Log.d(TAG, "Current: " + new Date(currentTimeMillis));
        Log.d(TAG, "Showtime: " + showtime);
        Log.d(TAG, "Delay to notification: " + (delay / 1000) + " seconds");

        if (delay <= 0) {
            // Nếu suất chiếu trong vòng 2 giờ nữa, hiện thông báo ngay lập tức
            Log.d(TAG, "Sending immediate notification");
            sendNotificationNow(movieTitle);
        } else {
            // Lên lịch thông báo bằng WorkManager
            Data inputData = new Data.Builder()
                    .putString("title", movieTitle)
                    .build();

            OneTimeWorkRequest workRequest = new OneTimeWorkRequest.Builder(NotificationWorker.class)
                    .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .setInputData(inputData)
                    .addTag("movie_reminder")
                    .build();

            WorkManager.getInstance(this).enqueue(workRequest);
        }
    }

    private void sendNotificationNow(String movieTitle) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, "movie_channel")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Movie Starting Soon!")
                .setContentText("Your movie '" + movieTitle + "' starts in less than 2 hours.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);
        nm.notify((int) System.currentTimeMillis(), builder.build());
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel("movie_channel", "Movie Alerts", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Notifications for upcoming movies");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    // Worker class must be public and static for WorkManager to instantiate it
    public static class NotificationWorker extends Worker {
        public NotificationWorker(@NonNull Context context, @NonNull WorkerParameters params) {
            super(context, params);
        }

        @NonNull
        @Override
        public Result doWork() {
            String movie = getInputData().getString("title");
            Log.d("NotificationWorker", "Running worker for: " + movie);
            
            NotificationManager nm = (NotificationManager) getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationCompat.Builder builder = new NotificationCompat.Builder(getApplicationContext(), "movie_channel")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Movie Reminder")
                    .setContentText("Your movie '" + movie + "' starts in 2 hours!")
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true);

            if (nm != null) {
                nm.notify((int) System.currentTimeMillis(), builder.build());
            }
            return Result.success();
        }
    }
}
