pipeline {
    agent any
    /********************************************************************
     * 🌍 GLOBAL ENV
     ********************************************************************/
    environment {
    }

    /********************************************************************
     * 🧩 PARAMETERS
     ********************************************************************/
    parameters {
        booleanParam(name: 'Deploy_ansible', defaultValue: false, description: 'Сценарий установки на linux server')
    }
    /********************************************************************
     * ⚙️ OPTIONS
     ********************************************************************/
    options {
        disableConcurrentBuilds()
        ansiColor('xterm')
        timestamps()
    }
    stages {
        /******************************************************************
         * 📦 1) CHECKOUT SOURCE
         ******************************************************************/
        stage('Checkout') {
            steps {
                echo '\033[35m============ CHECKOUT SOURCE ===============\033[0m'
                checkout scm
                sh 'pwd && ls -la && ls -R helm || true'
            }
        } stage('Deploy_ansible') {
            when {
                expression { params.Deploy_ansible == true }
            }
            steps {
                dir('ansible') {
                    sh '''
                ansible --version

                ansible-playbook \
                    -i inventory/hosts.yaml \
                    playbooks/playbook.yaml
            '''
                }
            }
        }
    }
}